from __future__ import annotations

import fcntl
import json
import os
import re
import signal
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

from .config import Settings
from .secrets_filter import redact_secrets

TASK_ID_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,63}$")
MAX_DIFF_CHARS = 250_000
MAX_REPORT_CHARS = 250_000
CACHE_TTL_SECONDS = 30.0
CLAUDE_BIN = "/usr/local/libexec/voxspire-harness/claude/bin/claude"
NODE_BIN_DIR = "/usr/local/libexec/voxspire-harness/node-24.23.0/bin"
CLAUDE_PROBE_COOLDOWN_SECONDS = 30.0
_TITLE_PREFIXES = (
    "Задание Harness:",
    "Контекст запуска:",
    "Продолжение задачи:",
)

_CODEX_QUOTA_SCANNER = r"""
import json, sys
from pathlib import Path

root = Path(sys.argv[1])
if not root.exists():
    print("null")
    raise SystemExit(0)

files = sorted(root.rglob("*.jsonl"), reverse=True)[:15]
for path in files:
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        continue
    best = None
    for line in reversed(lines):
        if "token_count" not in line or "rate_limits" not in line:
            continue
        try:
            obj = json.loads(line)
        except ValueError:
            continue
        payload = obj.get("payload") if isinstance(obj.get("payload"), dict) else obj
        if payload.get("type") != "token_count":
            continue
        rl = payload.get("rate_limits")
        if not isinstance(rl, dict):
            continue
        if rl.get("primary") is None and rl.get("secondary") is None:
            continue
        info = payload.get("info") if isinstance(payload.get("info"), dict) else {}
        cand = {
            "measured_at": obj.get("timestamp"),
            "limit_id": rl.get("limit_id"),
            "plan_type": rl.get("plan_type"),
            "credits": rl.get("credits"),
            "context_window": info.get("model_context_window"),
            "primary": rl.get("primary"),
            "secondary": rl.get("secondary"),
        }
        if rl.get("limit_id") == "codex":
            print(json.dumps(cand, ensure_ascii=False))
            raise SystemExit(0)
        if best is None:
            best = cand
    if best is not None:
        print(json.dumps(best, ensure_ascii=False))
        raise SystemExit(0)

print("null")
"""


def _parse_iso_dt(value: str | None) -> datetime | None:
    if not value or not isinstance(value, str):
        return None
    raw = value.strip()
    if not raw:
        return None
    if raw.endswith("Z"):
        raw = raw[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(raw)
    except ValueError:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def _epoch_to_iso(value: Any) -> str | None:
    if not isinstance(value, (int, float)):
        return None
    try:
        return datetime.fromtimestamp(float(value), tz=timezone.utc).isoformat()
    except (OverflowError, OSError, ValueError):
        return None


def _extract_task_title(task_file: Path, fallback_id: str) -> str:
    if not task_file.exists():
        return fallback_id
    try:
        with task_file.open("r", encoding="utf-8", errors="replace") as f:
            for _ in range(25):
                line = f.readline()
                if not line:
                    break
                stripped = line.strip()
                if stripped.startswith("# ") and not stripped.startswith("##"):
                    title = stripped[2:].strip()
                    for prefix in _TITLE_PREFIXES:
                        if title.startswith(prefix):
                            title = title[len(prefix) :].strip()
                            break
                    if title:
                        return title[:160]
    except OSError:
        pass
    return fallback_id


# Шаблон кнопки «Среда предоставлена» в панели: пока поля не заполнены, закрывать согласование нельзя.
APPROVAL_TEMPLATE_PLACEHOLDERS = ("<что именно>", "<путь или доступ>", "<команды или порядок>")
# Общие фразы, которые ничего не сообщают агенту о том, что и где предоставлено.
_GENERIC_PROVIDED_SENTENCES = (
    "запрошенная среда и данные предоставлены",
    "запрошенная среда предоставлена",
    "среда и данные предоставлены",
    "среда предоставлена",
    "продолжай выполнение и проверки",
    "продолжай выполнение",
)


def _norm_text(text: str) -> str:
    return re.sub(r"\s+", " ", re.sub(r"[^\w\s/.-]", " ", (text or "").lower().replace("ё", "е"))).strip()


def approval_note_problem(note: str) -> str | None:
    """Почему комментарий нельзя отправить агенту как решение по согласованию (или None)."""
    cleaned = (note or "").strip()
    if not cleaned:
        return "Укажите комментарий оператора для агента."
    left = [ph for ph in APPROVAL_TEMPLATE_PLACEHOLDERS if ph in cleaned]
    if left:
        return "Заполните шаблон: " + ", ".join(left) + "."
    norm = _norm_text(cleaned)
    if "предоставл" in norm:
        rest = norm
        for sentence in _GENERIC_PROVIDED_SENTENCES:
            rest = rest.replace(sentence, " ")
        if len(re.sub(r"[\s.]", "", rest)) < 40:
            return ("Комментарий только утверждает, что среда предоставлена, но не говорит, что именно и где. "
                    "Кнопка ничего не создаёт: сначала доставьте среду (файлы, доступы, сервисы), "
                    "затем опишите агенту, что предоставлено, где лежит и как этим пользоваться.")
    return None


def _approval_tokens(item: Any) -> set[str]:
    text = item if isinstance(item, str) else json.dumps(item, ensure_ascii=False)
    return {w for w in re.findall(r"[\w@./-]{4,}", (text or "").lower())}


def approval_repeats(state: dict[str, Any], threshold: float = 0.5) -> list[dict[str, Any] | None]:
    """Для каждого текущего запроса — последнее прошлое закрытие похожего запроса (или None).

    Повтор означает: оператор уже закрывал такой запрос, а агент снова сообщает, что этого нет.
    """
    current = state.get("approval_requests") or []
    resolutions = state.get("approval_resolutions") or []
    out: list[dict[str, Any] | None] = []
    for req in current:
        a = _approval_tokens(req)
        found = None
        for res in reversed(resolutions):
            for old in res.get("requests") or []:
                b = _approval_tokens(old)
                if a and b and len(a & b) / min(len(a), len(b)) >= threshold:
                    found = {"iteration": res.get("iteration"), "at": res.get("at"), "note": res.get("note")}
                    break
            if found:
                break
        out.append(found)
    return out


class HarnessError(Exception):
    def __init__(self, message: str, status_code: int = 400) -> None:
        super().__init__(message)
        self.message = message
        self.status_code = status_code


def validate_task_id(task_id: str) -> str:
    if not TASK_ID_RE.fullmatch(task_id):
        raise HarnessError(f"Invalid task_id: {task_id}", status_code=400)
    return task_id


def _mtime_iso(path: Path) -> str | None:
    if not path.exists():
        return None
    return datetime.fromtimestamp(path.stat().st_mtime, tz=timezone.utc).isoformat()


def _is_lock_held(lock_path: Path) -> bool:
    if not lock_path.exists():
        return False
    try:
        with lock_path.open("r+") as f:
            try:
                fcntl.flock(f.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                fcntl.flock(f.fileno(), fcntl.LOCK_UN)
                return False
            except BlockingIOError:
                return True
    except OSError:
        return False


def _find_harness_processes() -> list[dict[str, Any]]:
    """Find running supervisor.py or task_queue.py processes safely."""
    procs: list[dict[str, Any]] = []
    try:
        out = subprocess.check_output(
            ["pgrep", "-af", r"(supervisor\.py|task_queue\.py)"],
            text=True,
            stderr=subprocess.DEVNULL,
        )
    except subprocess.CalledProcessError:
        return procs
    except FileNotFoundError:
        return procs

    for line in out.splitlines():
        line = line.strip()
        if not line:
            continue
        parts = line.split(" ", 1)
        if len(parts) != 2:
            continue
        try:
            pid = int(parts[0])
        except ValueError:
            continue
        cmd = parts[1]
        if "pgrep" in cmd:
            continue
        task_match = re.search(r"--task-id\s+([a-z0-9][a-z0-9_-]{0,63})", cmd)
        procs.append(
            {
                "pid": pid,
                "command": cmd,
                "task_id": task_match.group(1) if task_match else None,
            }
        )
    return procs


def _read_json(path: Path) -> dict[str, Any] | None:
    if not path.exists():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


def _task_questions(run_dir: Path, state: dict[str, Any]) -> list[dict[str, Any]]:
    raw_questions = state.get("questions", {})
    answers = state.get("answers", {})
    pending = _read_json(run_dir / "pending-answers.json") or {}
    conflicts = state.get("answer_conflicts", {})
    items: list[dict[str, Any]] = []
    if isinstance(raw_questions, dict):
        for qid, qval in raw_questions.items():
            if isinstance(qval, dict):
                entry = dict(qval)
                entry.setdefault("id", str(qid))
            else:
                entry = {"id": str(qid), "question": str(qval)}
            items.append(entry)
    elif isinstance(raw_questions, list):
        for idx, qval in enumerate(raw_questions):
            if isinstance(qval, dict):
                entry = dict(qval)
                entry.setdefault("id", f"q_{idx}")
            else:
                entry = {"id": f"q_{idx}", "question": str(qval)}
            items.append(entry)

    for item in items:
        qid = item.get("id")
        ans = answers.get(qid)
        queued = pending.get(qid) if not ans else None
        item["answered"] = ans is not None
        item["pending"] = queued is not None
        item["answer_data"] = ans or queued
        item["conflict"] = conflicts.get(qid) if not queued else None
    # Applied answers are removed from the Supervisor's open questions.
    known = {item["id"] for item in items}
    for qid, ans in answers.items():
        if qid not in known:
            items.append(dict(id=qid, question=ans.get("question", qid),
                              answered=True, pending=False, answer_data=ans))
    return items


class HarnessService:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.root = settings.harness_root
        self.workspace_root = settings.workspace_root
        self._json_cache: dict[str, tuple[tuple[int, int], Any]] = {}
        self._iter_metrics_cache: dict[
            str,
            tuple[
                tuple[tuple[int, int] | None, tuple[int, int] | None, tuple[int, int] | None],
                dict[str, Any],
            ],
        ] = {}
        self._codex_quota_cache: tuple[float, dict[str, Any] | None] | None = None
        self._runners_cache: tuple[float, dict[str, Any]] | None = None
        self._claude_auth_cache: tuple[float, dict[str, Any] | None] | None = None
        self._scheduler_cache: tuple[float, dict[str, Any]] | None = None
        self._last_claude_probe_ts: float = 0.0

    def _file_sig(self, path: Path) -> tuple[int, int] | None:
        try:
            st = path.stat()
            return (st.st_mtime_ns, st.st_size)
        except OSError:
            return None

    def _read_json_cached(self, path: Path) -> dict[str, Any] | None:
        sig = self._file_sig(path)
        if sig is None:
            return None
        key = str(path)
        cached = self._json_cache.get(key)
        if cached and cached[0] == sig:
            return cached[1]
        try:
            data = json.loads(path.read_text(encoding="utf-8", errors="replace"))
        except (OSError, ValueError):
            return None
        if isinstance(data, dict):
            self._json_cache[key] = (sig, data)
            return data
        return None

    def _parse_iteration_metrics(self, iter_dir: Path) -> dict[str, Any]:
        events_file = iter_dir / "events.jsonl"
        runner_file = iter_dir / "runner.json"
        rl_file = iter_dir / "rate-limit.json"
        cache_sig = (
            self._file_sig(events_file),
            self._file_sig(runner_file),
            self._file_sig(rl_file),
        )
        cache_key = str(iter_dir)
        cached = self._iter_metrics_cache.get(cache_key)
        if cached and cached[0] == cache_sig:
            return cached[1]

        runner_json = self._read_json_cached(runner_file) or {}
        iter_runner = runner_json.get("runner") if isinstance(runner_json.get("runner"), str) else None
        iter_model = runner_json.get("model") if isinstance(runner_json.get("model"), str) else None
        iter_effort = runner_json.get("effort") if isinstance(runner_json.get("effort"), str) else None

        rl_json = self._read_json_cached(rl_file)

        detected_runner = iter_runner
        num_turns = 0
        duration_ms = 0
        cost_usd = 0.0
        has_cost = False
        credential_expires_at: str | None = None

        input_tokens = 0
        uncached_input_tokens = 0
        cached_tokens = 0
        cache_write_tokens = 0
        output_tokens = 0
        reasoning_tokens = 0

        models: dict[str, dict[str, Any]] = {}
        claude_rate_limit: dict[str, Any] | None = None
        rejected_rl: dict[str, Any] | None = None
        claude_telemetry: dict[str, Any] | None = None

        if events_file.exists():
            try:
                with events_file.open("r", encoding="utf-8", errors="replace") as f:
                    for line in f:
                        s = line.strip()
                        if not s.startswith("{"):
                            continue
                        try:
                            ev = json.loads(s)
                        except ValueError:
                            continue
                        if not isinstance(ev, dict):
                            continue
                        ev_type = ev.get("type")

                        if ev_type == "turn.completed" and isinstance(ev.get("usage"), dict):
                            if not detected_runner:
                                detected_runner = "codex"
                            u = ev["usage"]
                            in_t = int(u.get("input_tokens") or 0)
                            c_t = int(u.get("cached_input_tokens") or 0)
                            cw_t = int(u.get("cache_write_input_tokens") or 0)
                            out_t = int(u.get("output_tokens") or 0)
                            reas_t = int(u.get("reasoning_output_tokens") or 0)
                            unc_t = max(0, in_t - c_t)

                            input_tokens += in_t
                            uncached_input_tokens += unc_t
                            cached_tokens += c_t
                            cache_write_tokens += cw_t
                            output_tokens += out_t
                            reasoning_tokens += reas_t
                            num_turns += 1

                            m_key = iter_model or "codex-default"
                            entry = models.setdefault(
                                m_key,
                                {
                                    "model": m_key,
                                    "runner": "codex",
                                    "input_tokens": 0,
                                    "uncached_input_tokens": 0,
                                    "cached_tokens": 0,
                                    "cache_write_tokens": 0,
                                    "output_tokens": 0,
                                    "reasoning_tokens": 0,
                                    "total_tokens": 0,
                                    "cost_usd": None,
                                    "context_window": None,
                                },
                            )
                            entry["input_tokens"] += in_t
                            entry["uncached_input_tokens"] += unc_t
                            entry["cached_tokens"] += c_t
                            entry["cache_write_tokens"] += cw_t
                            entry["output_tokens"] += out_t
                            entry["reasoning_tokens"] += reas_t
                            entry["total_tokens"] += in_t + out_t

                        elif ev_type == "rate_limit_event":
                            if not detected_runner:
                                detected_runner = "claude"
                            info = ev.get("rate_limit_info")
                            if isinstance(info, dict):
                                written_at = ev.get("written_at") or _mtime_iso(events_file)
                                claude_rate_limit = {
                                    "info": info,
                                    "written_at": written_at,
                                }
                                if info.get("status") == "rejected":
                                    rejected_rl = {
                                        "kind": "RATE_LIMITED",
                                        "resets_at": info.get("resetsAt") or info.get("resets_at"),
                                        "resets_in_seconds": None,
                                        "source": "rate_limit_event",
                                        "at": written_at,
                                    }

                        elif ev_type == "result":
                            if not detected_runner and (
                                "modelUsage" in ev or "total_cost_usd" in ev or "subtype" in ev
                            ):
                                detected_runner = "claude"
                            if isinstance(ev.get("num_turns"), (int, float)):
                                num_turns += int(ev["num_turns"])
                            if isinstance(ev.get("duration_ms"), (int, float)):
                                duration_ms += int(ev["duration_ms"])
                            if isinstance(ev.get("total_cost_usd"), (int, float)):
                                cost_usd += float(ev["total_cost_usd"])
                                has_cost = True
                            if isinstance(ev.get("credential_expires_at"), str):
                                credential_expires_at = ev["credential_expires_at"]

                            u = ev.get("usage")
                            cache_creation_5m = 0
                            cache_creation_1h = 0
                            web_search_requests = 0
                            web_fetch_requests = 0
                            service_tier = None
                            speed = None
                            inference_geo = None
                            if isinstance(u, dict):
                                unc_t = int(u.get("input_tokens") or 0)
                                c_t = int(u.get("cache_read_input_tokens") or 0)
                                cw_t = int(u.get("cache_creation_input_tokens") or 0)
                                in_t = unc_t + c_t + cw_t
                                out_t = int(u.get("output_tokens") or 0)
                                out_det = u.get("output_tokens_details")
                                reas_t = (
                                    int(out_det.get("thinking_tokens") or 0)
                                    if isinstance(out_det, dict)
                                    else 0
                                )
                                cc = u.get("cache_creation")
                                if isinstance(cc, dict):
                                    cache_creation_5m = int(cc.get("ephemeral_5m_input_tokens") or 0)
                                    cache_creation_1h = int(cc.get("ephemeral_1h_input_tokens") or 0)
                                stu = u.get("server_tool_use")
                                if isinstance(stu, dict):
                                    web_search_requests = int(stu.get("web_search_requests") or 0)
                                    web_fetch_requests = int(stu.get("web_fetch_requests") or 0)
                                service_tier = u.get("service_tier")
                                speed = u.get("speed")
                                inference_geo = u.get("inference_geo")
                                input_tokens += in_t
                                uncached_input_tokens += unc_t
                                cached_tokens += c_t
                                cache_write_tokens += cw_t
                                output_tokens += out_t
                                reasoning_tokens += reas_t

                            if (
                                detected_runner == "claude"
                                or "modelUsage" in ev
                                or "fast_mode_state" in ev
                                or service_tier is not None
                            ):
                                prev_ct = claude_telemetry or {}
                                claude_telemetry = {
                                    "service_tier": service_tier or prev_ct.get("service_tier"),
                                    "speed": speed or prev_ct.get("speed"),
                                    "inference_geo": inference_geo or prev_ct.get("inference_geo"),
                                    "fast_mode_state": ev.get("fast_mode_state")
                                    or prev_ct.get("fast_mode_state"),
                                    "fast_mode_disabled_reason": ev.get("fast_mode_disabled_reason")
                                    or prev_ct.get("fast_mode_disabled_reason"),
                                    "ttft_ms": ev.get("ttft_ms")
                                    if ev.get("ttft_ms") is not None
                                    else prev_ct.get("ttft_ms"),
                                    "duration_api_ms": ev.get("duration_api_ms")
                                    if ev.get("duration_api_ms") is not None
                                    else prev_ct.get("duration_api_ms"),
                                    "cache_creation_5m_tokens": prev_ct.get("cache_creation_5m_tokens", 0)
                                    + cache_creation_5m,
                                    "cache_creation_1h_tokens": prev_ct.get("cache_creation_1h_tokens", 0)
                                    + cache_creation_1h,
                                    "web_search_requests": prev_ct.get("web_search_requests", 0)
                                    + web_search_requests,
                                    "web_fetch_requests": prev_ct.get("web_fetch_requests", 0)
                                    + web_fetch_requests,
                                }

                            mu = ev.get("modelUsage")
                            if isinstance(mu, dict):
                                for raw_m, m_info in mu.items():
                                    if not isinstance(m_info, dict):
                                        continue
                                    m_name = str(m_info.get("canonicalModel") or raw_m)
                                    m_unc = int(m_info.get("inputTokens") or 0)
                                    m_c = int(m_info.get("cacheReadInputTokens") or 0)
                                    m_cw = int(m_info.get("cacheCreationInputTokens") or 0)
                                    m_in = m_unc + m_c + m_cw
                                    m_out = int(m_info.get("outputTokens") or 0)
                                    m_reas = int(m_info.get("thinkingTokens") or 0)
                                    m_cost = m_info.get("costUSD")
                                    m_ctx = m_info.get("contextWindow")
                                    m_max_out = m_info.get("maxOutputTokens")
                                    m_prov = m_info.get("provider")
                                    m_basis = m_info.get("costBasis")
                                    entry = models.setdefault(
                                        m_name,
                                        {
                                            "model": m_name,
                                            "runner": "claude",
                                            "input_tokens": 0,
                                            "uncached_input_tokens": 0,
                                            "cached_tokens": 0,
                                            "cache_write_tokens": 0,
                                            "output_tokens": 0,
                                            "reasoning_tokens": 0,
                                            "total_tokens": 0,
                                            "cost_usd": 0.0,
                                            "context_window": m_ctx,
                                            "max_output_tokens": m_max_out,
                                            "provider": m_prov,
                                            "cost_basis": m_basis,
                                        },
                                    )
                                    entry["input_tokens"] += m_in
                                    entry["uncached_input_tokens"] += m_unc
                                    entry["cached_tokens"] += m_c
                                    entry["cache_write_tokens"] += m_cw
                                    entry["output_tokens"] += m_out
                                    entry["reasoning_tokens"] += m_reas
                                    entry["total_tokens"] += m_in + m_out
                                    if isinstance(m_cost, (int, float)):
                                        entry["cost_usd"] = (entry["cost_usd"] or 0.0) + float(m_cost)
                                    if m_ctx:
                                        entry["context_window"] = m_ctx
                                    if m_max_out:
                                        entry["max_output_tokens"] = m_max_out
                                    if m_prov:
                                        entry["provider"] = m_prov
                                    if m_basis:
                                        entry["cost_basis"] = m_basis
                                if not iter_model and mu:
                                    iter_model = str(next(iter(mu.keys())))
            except OSError:
                pass

        if not detected_runner and events_file.exists():
            detected_runner = "codex"

        total_tokens = input_tokens + output_tokens
        updated_at = _mtime_iso(events_file) or _mtime_iso(iter_dir)

        rate_limit_hit: dict[str, Any] | None = None
        if isinstance(rl_json, dict) and rl_json:
            rate_limit_hit = {
                "kind": rl_json.get("kind") or "RATE_LIMITED",
                "resets_at": rl_json.get("resets_at"),
                "resets_in_seconds": rl_json.get("resets_in_seconds"),
                "source": "rate-limit.json",
                "at": _mtime_iso(rl_file) or updated_at,
            }
        elif rejected_rl:
            rate_limit_hit = rejected_rl

        metrics = {
            "runner": detected_runner,
            "model": iter_model,
            "effort": iter_effort,
            "updated_at": updated_at,
            "input_tokens": input_tokens,
            "uncached_input_tokens": uncached_input_tokens,
            "cached_tokens": cached_tokens,
            "cache_write_tokens": cache_write_tokens,
            "output_tokens": output_tokens,
            "reasoning_tokens": reasoning_tokens,
            "total_tokens": total_tokens,
            "cost_usd": round(cost_usd, 6) if has_cost else None,
            "duration_ms": duration_ms or None,
            "num_turns": num_turns,
            "models": models,
            "claude_rate_limit": claude_rate_limit,
            "claude_telemetry": claude_telemetry,
            "credential_expires_at": credential_expires_at,
            "rate_limit_hit": rate_limit_hit,
        }
        self._iter_metrics_cache[cache_key] = (cache_sig, metrics)
        return metrics

    def _read_codex_quota(self, force_refresh: bool = False) -> dict[str, Any] | None:
        now = time.monotonic()
        if (
            not force_refresh
            and self._codex_quota_cache is not None
            and (now - self._codex_quota_cache[0]) < CACHE_TTL_SECONDS
        ):
            return self._codex_quota_cache[1]

        sessions_dir = self.workspace_root.parent / ".codex" / "sessions"
        parsed: dict[str, Any] | None = None

        direct_readable = False
        try:
            if sessions_dir.exists() and os.access(sessions_dir, os.R_OK | os.X_OK):
                files = sorted(sessions_dir.rglob("*.jsonl"), reverse=True)[:15]
                direct_readable = True
                best = None
                for path in files:
                    try:
                        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
                    except OSError:
                        direct_readable = False
                        break
                    for line in reversed(lines):
                        if "token_count" not in line or "rate_limits" not in line:
                            continue
                        try:
                            obj = json.loads(line)
                        except ValueError:
                            continue
                        payload = obj.get("payload") if isinstance(obj.get("payload"), dict) else obj
                        if payload.get("type") != "token_count":
                            continue
                        rl = payload.get("rate_limits")
                        if not isinstance(rl, dict):
                            continue
                        if rl.get("primary") is None and rl.get("secondary") is None:
                            continue
                        info = payload.get("info") if isinstance(payload.get("info"), dict) else {}
                        cand = {
                            "measured_at": obj.get("timestamp"),
                            "limit_id": rl.get("limit_id"),
                            "plan_type": rl.get("plan_type"),
                            "credits": rl.get("credits"),
                            "context_window": info.get("model_context_window"),
                            "primary": rl.get("primary"),
                            "secondary": rl.get("secondary"),
                        }
                        if rl.get("limit_id") == "codex":
                            best = cand
                            break
                        if best is None:
                            best = cand
                    if best is not None:
                        break
                parsed = best
        except OSError:
            direct_readable = False

        if not direct_readable:
            try:
                res = self._run_agent_ro(
                    ["/usr/bin/python3", "-c", _CODEX_QUOTA_SCANNER, str(sessions_dir)],
                    timeout=10,
                )
                if res.returncode == 0 and res.stdout.strip():
                    data = json.loads(res.stdout.strip())
                    if isinstance(data, dict):
                        parsed = data
            except (OSError, ValueError, subprocess.SubprocessError):
                parsed = None

        self._codex_quota_cache = (now, parsed)
        return parsed

    def _read_claude_auth_status(self, force_refresh: bool = False) -> dict[str, Any] | None:
        now = time.monotonic()
        if (
            not force_refresh
            and self._claude_auth_cache is not None
            and (now - self._claude_auth_cache[0]) < 60.0
        ):
            return self._claude_auth_cache[1]

        if not (os.path.isfile(CLAUDE_BIN) and os.access(CLAUDE_BIN, os.X_OK)):
            self._claude_auth_cache = (now, None)
            return None

        agent_home = self.workspace_root.parent
        parsed: dict[str, Any] | None = None
        try:
            res = subprocess.run(
                [
                    "/usr/bin/sudo",
                    "-n",
                    "-H",
                    "-u",
                    "voxspire-agent",
                    "/usr/bin/env",
                    "-i",
                    f"HOME={agent_home}",
                    f"CLAUDE_CONFIG_DIR={agent_home / '.claude'}",
                    f"PATH={NODE_BIN_DIR}:/usr/bin:/bin",
                    CLAUDE_BIN,
                    "auth",
                    "status",
                ],
                capture_output=True,
                text=True,
                timeout=8,
                check=False,
            )
            if res.returncode == 0 and res.stdout.strip():
                raw = json.loads(res.stdout.strip())
                if isinstance(raw, dict):
                    parsed = {
                        "logged_in": bool(raw.get("loggedIn")),
                        "auth_method": raw.get("authMethod"),
                        "api_provider": raw.get("apiProvider"),
                        "subscription_type": raw.get("subscriptionType"),
                        "org_name": raw.get("orgName"),
                        "login_expires_at": raw.get("loginExpiresAt"),
                    }
        except (OSError, ValueError, subprocess.SubprocessError):
            parsed = None

        self._claude_auth_cache = (now, parsed)
        return parsed

    def _get_scheduler_status(self) -> dict[str, Any]:
        now = time.monotonic()
        if self._scheduler_cache is not None and (now - self._scheduler_cache[0]) < 30.0:
            return self._scheduler_cache[1]
        timer_active: bool | None = None
        try:
            res = subprocess.run(
                ["systemctl", "is-active", "voxspire-harness.timer"],
                capture_output=True,
                text=True,
                timeout=3,
                check=False,
            )
            out = res.stdout.strip()
            if out in ("active", "inactive", "failed", "activating", "deactivating"):
                timer_active = out == "active"
        except (OSError, subprocess.SubprocessError):
            timer_active = None
        data = {"timer_active": timer_active, "interval_seconds": 60}
        self._scheduler_cache = (now, data)
        return data

    def probe_claude_quota(self) -> dict[str, Any]:
        now_mono = time.monotonic()
        if (
            self._last_claude_probe_ts > 0
            and (now_mono - self._last_claude_probe_ts) < CLAUDE_PROBE_COOLDOWN_SECONDS
        ):
            rem = max(
                1,
                int(CLAUDE_PROBE_COOLDOWN_SECONDS - (now_mono - self._last_claude_probe_ts)),
            )
            return {
                "probed": False,
                "cooldown_remaining_seconds": rem,
                "usage": self.get_usage_dashboard(refresh=False),
            }

        if not (os.path.isfile(CLAUDE_BIN) and os.access(CLAUDE_BIN, os.X_OK)):
            raise HarnessError("Claude Code CLI не установлен на этом сервере", status_code=400)

        agent_home = self.workspace_root.parent
        cmd = [
            "/usr/bin/sudo",
            "-n",
            "-H",
            "-u",
            "voxspire-agent",
            "/usr/bin/env",
            "-i",
            f"HOME={agent_home}",
            "USER=voxspire-agent",
            "LOGNAME=voxspire-agent",
            f"CLAUDE_CONFIG_DIR={agent_home / '.claude'}",
            f"PATH={NODE_BIN_DIR}:/usr/local/bin:/usr/bin:/bin",
            "LANG=C.UTF-8",
            "/bin/sh",
            "-ec",
            'cd /tmp; if [ -f "$CLAUDE_CONFIG_DIR/auth.env" ]; then set -a; . "$CLAUDE_CONFIG_DIR/auth.env"; set +a; fi; exec "$@"',
            "sh",
            CLAUDE_BIN,
            "-p",
            "--output-format",
            "stream-json",
            "--verbose",
            "--model",
            "haiku",
            "--max-turns",
            "1",
            "--tools",
            "",
            "--setting-sources",
            "",
            "--strict-mcp-config",
        ]
        try:
            res = subprocess.run(
                cmd,
                input="OK",
                capture_output=True,
                text=True,
                timeout=25,
                check=False,
            )
        except (OSError, subprocess.SubprocessError) as exc:
            raise HarnessError(f"Ошибка запуска замера Claude Code: {exc}", status_code=500)

        latest_info: dict[str, Any] | None = None
        written_at: str | None = None
        cred_exp: str | None = None
        telemetry: dict[str, Any] = {}

        for line in (res.stdout or "").splitlines():
            s = line.strip()
            if not s.startswith("{"):
                continue
            try:
                ev = json.loads(s)
            except ValueError:
                continue
            if not isinstance(ev, dict):
                continue
            ev_type = ev.get("type")
            if ev_type == "rate_limit_event" and isinstance(ev.get("rate_limit_info"), dict):
                latest_info = ev["rate_limit_info"]
                written_at = ev.get("written_at") or datetime.now(timezone.utc).isoformat()
            elif ev_type == "result":
                if isinstance(ev.get("credential_expires_at"), str):
                    cred_exp = ev["credential_expires_at"]
                u = ev.get("usage") if isinstance(ev.get("usage"), dict) else {}
                mu = ev.get("modelUsage") if isinstance(ev.get("modelUsage"), dict) else {}
                first_m = next((v for v in mu.values() if isinstance(v, dict)), None)
                telemetry = {
                    "service_tier": u.get("service_tier"),
                    "speed": u.get("speed"),
                    "inference_geo": u.get("inference_geo"),
                    "fast_mode_state": ev.get("fast_mode_state"),
                    "fast_mode_disabled_reason": ev.get("fast_mode_disabled_reason"),
                    "ttft_ms": ev.get("ttft_ms"),
                    "duration_api_ms": ev.get("duration_api_ms"),
                    "context_window": first_m.get("contextWindow") if first_m else None,
                    "max_output_tokens": first_m.get("maxOutputTokens") if first_m else None,
                    "model": (first_m.get("canonicalModel") if first_m else None),
                }
                if not written_at:
                    written_at = ev.get("written_at") or datetime.now(timezone.utc).isoformat()

        if latest_info is None and not telemetry:
            err_msg = redact_secrets((res.stderr or res.stdout or "").strip())
            raise HarnessError(
                f"Не удалось получить данные о лимитах Claude Code: {err_msg[:300] or f'exit {res.returncode}'}",
                status_code=502,
            )

        snapshot = {
            "written_at": written_at or datetime.now(timezone.utc).isoformat(),
            "info": latest_info or {},
            "credential_expires_at": cred_exp,
            "telemetry": telemetry,
        }
        snapshot_path = self.root / "runs" / "claude_quota_snapshot.json"
        snapshot_path.parent.mkdir(parents=True, exist_ok=True)
        tmp_path = snapshot_path.with_suffix(".json.tmp")
        tmp_path.write_text(json.dumps(snapshot, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp_path, snapshot_path)

        self._last_claude_probe_ts = time.monotonic()
        self._claude_auth_cache = None
        self._runners_cache = None
        return {
            "probed": True,
            "measured_at": snapshot["written_at"],
            "usage": self.get_usage_dashboard(refresh=True),
        }

    def _collect_task_iterations(self, run_dir: Path) -> list[dict[str, Any]]:
        iterations: list[dict[str, Any]] = []
        if not run_dir.exists():
            return iterations
        for iter_dir in sorted(run_dir.glob("iteration-*")):
            if not iter_dir.is_dir():
                continue
            result_json = self._read_json_cached(iter_dir / "result.json")
            rate_limit_json = self._read_json_cached(iter_dir / "rate-limit.json")
            exit_code_file = iter_dir / "exit-code.txt"
            exit_code = (
                exit_code_file.read_text(encoding="utf-8", errors="replace").strip()
                if exit_code_file.exists()
                else None
            )
            events_file = iter_dir / "events.jsonl"
            stderr_file = iter_dir / "stderr.log"
            metrics = self._parse_iteration_metrics(iter_dir)
            iter_runner = metrics["runner"]
            if not iter_runner and events_file.exists():
                iter_runner = "codex"

            iterations.append(
                {
                    "name": iter_dir.name,
                    "number": int(iter_dir.name.split("-")[1])
                    if "-" in iter_dir.name and iter_dir.name.split("-")[1].isdigit()
                    else None,
                    "updated_at": _mtime_iso(iter_dir),
                    "exit_code": exit_code,
                    "has_events": events_file.exists(),
                    "events_bytes": events_file.stat().st_size if events_file.exists() else 0,
                    "stderr_bytes": stderr_file.stat().st_size if stderr_file.exists() else 0,
                    "rate_limit": rate_limit_json,
                    "runner": iter_runner,
                    "model": metrics["model"],
                    "effort": metrics["effort"],
                    "result": result_json,
                    "usage": {
                        "input_tokens": metrics["input_tokens"],
                        "uncached_input_tokens": metrics["uncached_input_tokens"],
                        "cached_tokens": metrics["cached_tokens"],
                        "cache_write_tokens": metrics["cache_write_tokens"],
                        "output_tokens": metrics["output_tokens"],
                        "reasoning_tokens": metrics["reasoning_tokens"],
                        "total_tokens": metrics["total_tokens"],
                        "cost_usd": metrics["cost_usd"],
                        "duration_ms": metrics["duration_ms"],
                        "num_turns": metrics["num_turns"],
                    },
                    "_metrics": metrics,
                }
            )
        return iterations

    def _build_task_overview(self, iterations: list[dict[str, Any]]) -> dict[str, Any]:
        latest_with_result = None
        for it in reversed(iterations):
            if isinstance(it.get("result"), dict):
                latest_with_result = it
                break

        latest_res = (latest_with_result or {}).get("result") or {}
        completed_latest = [
            str(x) for x in (latest_res.get("completed") or []) if str(x).strip()
        ]
        remaining = [
            str(x) for x in (latest_res.get("remaining") or []) if str(x).strip()
        ]
        errors = [
            str(x) for x in (latest_res.get("errors") or []) if str(x).strip()
        ]

        seen_completed = set(completed_latest)
        completed_history: list[dict[str, Any]] = []
        for it in reversed(iterations):
            if latest_with_result and it["name"] == latest_with_result["name"]:
                continue
            res = it.get("result") or {}
            for item in res.get("completed") or []:
                txt = str(item).strip()
                if not txt or txt in seen_completed:
                    continue
                seen_completed.add(txt)
                if len(completed_history) < 200:
                    completed_history.append(
                        {
                            "iteration": it["name"],
                            "number": it["number"],
                            "runner": it["runner"],
                            "item": txt,
                        }
                    )

        completed_preview = list(completed_latest)
        if len(completed_preview) < 4:
            for ch in completed_history:
                if len(completed_preview) >= 4:
                    break
                completed_preview.append(ch["item"])

        changed_files: list[str] = []
        seen_files: set[str] = set()
        for it in iterations:
            res = it.get("result") or {}
            for f in res.get("changed_files") or []:
                txt = str(f).strip()
                if txt and txt not in seen_files:
                    seen_files.add(txt)
                    changed_files.append(txt)

        tests_summary: dict[str, Any] | None = None
        for it in reversed(iterations):
            res = it.get("result") or {}
            tests = res.get("tests") or []
            if tests:
                counts = {
                    "pass": 0,
                    "fail": 0,
                    "skip": 0,
                    "not_run": 0,
                    "total": len(tests),
                    "iteration": it["name"],
                }
                for t in tests:
                    st = str((t or {}).get("status") or "").upper()
                    if st == "PASS":
                        counts["pass"] += 1
                    elif st == "FAIL":
                        counts["fail"] += 1
                    elif st == "SKIP":
                        counts["skip"] += 1
                    else:
                        counts["not_run"] += 1
                tests_summary = counts
                break

        usage_totals = {
            "input_tokens": 0,
            "uncached_input_tokens": 0,
            "cached_tokens": 0,
            "cache_write_tokens": 0,
            "output_tokens": 0,
            "reasoning_tokens": 0,
            "total_tokens": 0,
            "cost_usd": 0.0,
            "has_cost": False,
        }
        by_runner: dict[str, dict[str, Any]] = {}
        timeline: list[dict[str, Any]] = []

        for it in iterations:
            u = it["usage"]
            r_name = it.get("runner") or "codex"
            usage_totals["input_tokens"] += u["input_tokens"]
            usage_totals["uncached_input_tokens"] += u["uncached_input_tokens"]
            usage_totals["cached_tokens"] += u["cached_tokens"]
            usage_totals["cache_write_tokens"] += u["cache_write_tokens"]
            usage_totals["output_tokens"] += u["output_tokens"]
            usage_totals["reasoning_tokens"] += u["reasoning_tokens"]
            usage_totals["total_tokens"] += u["total_tokens"]
            if u["cost_usd"] is not None:
                usage_totals["cost_usd"] += u["cost_usd"]
                usage_totals["has_cost"] = True

            rb = by_runner.setdefault(
                r_name,
                {
                    "iterations": 0,
                    "input_tokens": 0,
                    "cached_tokens": 0,
                    "output_tokens": 0,
                    "total_tokens": 0,
                    "cost_usd": 0.0,
                    "has_cost": False,
                },
            )
            rb["iterations"] += 1
            rb["input_tokens"] += u["input_tokens"]
            rb["cached_tokens"] += u["cached_tokens"]
            rb["output_tokens"] += u["output_tokens"]
            rb["total_tokens"] += u["total_tokens"]
            if u["cost_usd"] is not None:
                rb["cost_usd"] += u["cost_usd"]
                rb["has_cost"] = True

            res = it.get("result") or {}
            timeline.append(
                {
                    "name": it["name"],
                    "number": it["number"],
                    "updated_at": it["updated_at"],
                    "runner": it["runner"],
                    "model": it["model"],
                    "effort": it["effort"],
                    "status": res.get("status")
                    or ("RATE_LIMITED" if it.get("rate_limit") else None),
                    "summary": res.get("summary"),
                    "completed_count": len(res.get("completed") or []),
                    "remaining_count": len(res.get("remaining") or []),
                    "total_tokens": u["total_tokens"],
                    "cost_usd": u["cost_usd"],
                    "rate_limited": bool(it.get("rate_limit") or it["_metrics"].get("rate_limit_hit")),
                }
            )

        for rb in by_runner.values():
            rb["cost_usd"] = round(rb["cost_usd"], 4) if rb["has_cost"] else None
            rb.pop("has_cost", None)

        return {
            "latest_result_iteration": latest_with_result["name"] if latest_with_result else None,
            "summary": latest_res.get("summary"),
            "next_step": latest_res.get("next_step"),
            "completed_latest": completed_latest,
            "completed_preview": completed_preview,
            "completed_history": completed_history,
            "total_completed_count": len(seen_completed),
            "remaining": remaining,
            "errors": errors,
            "changed_files": changed_files,
            "tests_summary": tests_summary,
            "usage_summary": {
                "input_tokens": usage_totals["input_tokens"],
                "uncached_input_tokens": usage_totals["uncached_input_tokens"],
                "cached_tokens": usage_totals["cached_tokens"],
                "cache_write_tokens": usage_totals["cache_write_tokens"],
                "output_tokens": usage_totals["output_tokens"],
                "reasoning_tokens": usage_totals["reasoning_tokens"],
                "total_tokens": usage_totals["total_tokens"],
                "cost_usd": round(usage_totals["cost_usd"], 4)
                if usage_totals["has_cost"]
                else None,
                "by_runner": by_runner,
            },
            "timeline": list(reversed(timeline)),
        }

    def _load_runner_config(self) -> dict[str, Any]:
        cfg_path = self.root / "runners.json"
        default = {
            "default_runner": "codex",
            "default_model": {"codex": None, "claude": None},
            "default_effort": {"codex": None, "claude": None},
        }
        if not cfg_path.exists():
            return default
        try:
            raw = json.loads(cfg_path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return default
        dr = raw.get("default_runner")
        if dr in ("codex", "claude"):
            default["default_runner"] = dr
        dm = raw.get("default_model")
        if isinstance(dm, dict):
            for k in ("codex", "claude"):
                if dm.get(k) is None or isinstance(dm.get(k), str):
                    default["default_model"][k] = dm.get(k)
        de = raw.get("default_effort")
        if isinstance(de, dict):
            for k in ("codex", "claude"):
                if de.get(k) is None or isinstance(de.get(k), str):
                    default["default_effort"][k] = de.get(k)
        return default

    def _resolve_runner(
        self, manifest: dict[str, Any], cfg: dict[str, Any]
    ) -> tuple[str, str | None, str | None]:
        conf_runner = manifest.get("configured_runner")
        if conf_runner in ("codex", "claude"):
            model = manifest.get("configured_model")
            if model is None:
                model = cfg["default_model"].get(conf_runner)
            effort = manifest.get("configured_effort")
            if effort is None:
                effort = cfg["default_effort"].get(conf_runner)
            return conf_runner, model, effort
        dr = cfg["default_runner"]
        return dr, cfg["default_model"].get(dr), cfg["default_effort"].get(dr)

    def _task_manifest(self, task_id: str) -> dict[str, Any]:
        validate_task_id(task_id)
        if task_id == "pilot-001":
            task_file = self.root / "tasks" / "pilot.md"
            if not task_file.exists():
                raise HarnessError("Task pilot-001 not found", status_code=404)
            return {
                "id": "pilot-001",
                "task_file": task_file,
                "workspace": self.workspace_root / "pilot",
                "profile": "pilot",
                "created_at": _mtime_iso(task_file),
                "configured_runner": None,
                "configured_model": None,
                "configured_effort": None,
            }

        manifest_path = self.root / "tasks" / f"{task_id}.json"
        if not manifest_path.exists():
            raise HarnessError(f"Task {task_id} not found", status_code=404)
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        return {
            "id": task_id,
            "task_file": self.root / "tasks" / f"{task_id}.md",
            "workspace": self.workspace_root / task_id,
            "profile": manifest.get("profile", "manual"),
            "created_at": manifest.get("created_at") or _mtime_iso(manifest_path),
            "configured_runner": manifest.get("runner"),
            "configured_model": manifest.get("model"),
            "configured_effort": manifest.get("effort"),
        }

    def _list_task_ids(self) -> list[str]:
        ids: list[str] = []
        if (self.root / "tasks" / "pilot.md").exists():
            ids.append("pilot-001")
        tasks_dir = self.root / "tasks"
        if tasks_dir.exists():
            for manifest in sorted(tasks_dir.glob("*.json")):
                if manifest.stem != "pilot-001":
                    ids.append(manifest.stem)
        return ids

    def list_tasks(self) -> dict[str, Any]:
        global_lock_held = _is_lock_held(self.root / "runs" / "execution.lock")
        active_procs = _find_harness_processes()
        runner_cfg = self._load_runner_config()
        tasks: list[dict[str, Any]] = []

        for task_id in self._list_task_ids():
            manifest = self._task_manifest(task_id)
            eff_runner, eff_model, eff_effort = self._resolve_runner(manifest, runner_cfg)
            run_dir = self.root / "runs" / task_id
            state_path = run_dir / "state.json"
            state = _read_json(state_path) or {"status": "QUEUED", "iteration": 0}
            questions = _task_questions(run_dir, state)
            open_questions = [q for q in questions if not q["answered"] and not q["pending"]]
            approvals = state.get("approval_requests", []) or []

            task_lock_held = _is_lock_held(run_dir / "supervisor.lock")
            task_procs = [p for p in active_procs if p.get("task_id") == task_id]
            updated_at = (
                _mtime_iso(state_path)
                or manifest.get("created_at")
            )
            rl_runner = state.get("rate_limited_runner")
            if state.get("status") == "RATE_LIMITED" and not rl_runner:
                rl_runner = "codex"

            iterations = self._collect_task_iterations(run_dir)
            overview = self._build_task_overview(iterations)
            usage_sum = overview["usage_summary"]

            tasks.append(
                {
                    "id": task_id,
                    "title": _extract_task_title(manifest["task_file"], task_id),
                    "status": state.get("status", "QUEUED"),
                    "iteration": state.get("iteration", 0),
                    "questions_count": len(open_questions),
                    "total_questions_count": len(questions),
                    "approval_requests_count": len(approvals),
                    "retry_at": state.get("retry_at"),
                    "profile": manifest["profile"],
                    "updated_at": updated_at,
                    "active_process": bool(task_lock_held or task_procs),
                    "pids": [p["pid"] for p in task_procs],
                    "runner": eff_runner,
                    "configured_runner": manifest.get("configured_runner"),
                    "model": eff_model,
                    "effort": eff_effort,
                    "last_runner": state.get("last_runner"),
                    "last_effort": state.get("last_effort"),
                    "rate_limited_runner": rl_runner,
                    "latest_summary": overview["summary"],
                    "latest_next_step": overview["next_step"],
                    "completed_count": len(overview["completed_latest"]),
                    "total_completed_count": overview["total_completed_count"],
                    "remaining_count": len(overview["remaining"]),
                    "latest_completed": overview["completed_preview"][:4],
                    "latest_remaining": overview["remaining"][:4],
                    "tests_summary": overview["tests_summary"],
                    "merge_requests": state.get("merge_requests") or [],
                    "mr_publish": state.get("mr_publish"),
                    "usage_summary": {
                        "total_tokens": usage_sum["total_tokens"],
                        "input_tokens": usage_sum["input_tokens"],
                        "cached_tokens": usage_sum["cached_tokens"],
                        "output_tokens": usage_sum["output_tokens"],
                        "cost_usd": usage_sum["cost_usd"],
                    },
                }
            )

        return {
            "tasks": tasks,
            "execution_lock_held": global_lock_held,
            "active_processes": active_procs,
            "scheduler": self._get_scheduler_status(),
        }

    def get_task_detail(self, task_id: str) -> dict[str, Any]:
        manifest = self._task_manifest(task_id)
        run_dir = self.root / "runs" / task_id
        state_path = run_dir / "state.json"
        state = _read_json(state_path) or {
            "task_id": task_id,
            "status": "QUEUED",
            "iteration": 0,
            "history": [],
            "questions": [],
            "answers": {},
            "approval_requests": [],
        }

        answers = state.get("answers", {})
        questions = _task_questions(run_dir, state)

        raw_iterations = self._collect_task_iterations(run_dir)
        overview = self._build_task_overview(raw_iterations)
        iterations = [{k: v for k, v in it.items() if k != "_metrics"} for it in raw_iterations]

        task_md_preview = ""
        if manifest["task_file"].exists():
            raw_md = manifest["task_file"].read_text(encoding="utf-8", errors="replace")
            task_md_preview = raw_md[:40_000]

        active_procs = [
            p for p in _find_harness_processes() if p.get("task_id") == task_id
        ]
        task_lock_held = _is_lock_held(run_dir / "supervisor.lock")
        runner_cfg = self._load_runner_config()
        eff_runner, eff_model, eff_effort = self._resolve_runner(manifest, runner_cfg)
        rl_runner = state.get("rate_limited_runner")
        if state.get("status") == "RATE_LIMITED" and not rl_runner:
            rl_runner = "codex"

        return {
            "id": task_id,
            "title": _extract_task_title(manifest["task_file"], task_id),
            "profile": manifest["profile"],
            "created_at": manifest["created_at"],
            "updated_at": _mtime_iso(state_path) or manifest["created_at"],
            "status": state.get("status", "QUEUED"),
            "iteration": state.get("iteration", 0),
            "retry_at": state.get("retry_at"),
            "active_process": bool(task_lock_held or active_procs),
            "execution_lock_held": _is_lock_held(self.root / "runs" / "execution.lock"),
            "pids": [p["pid"] for p in active_procs],
            "runner": eff_runner,
            "configured_runner": manifest.get("configured_runner"),
            "model": eff_model,
            "effort": eff_effort,
            "last_runner": state.get("last_runner"),
            "last_effort": state.get("last_effort"),
            "rate_limited_runner": rl_runner,
            "questions": questions,
            "answers": answers,
            "approval_requests": state.get("approval_requests", []) or [],
            "approval_repeats": approval_repeats(state),
            "merge_requests": state.get("merge_requests") or [],
            "mr_publish": state.get("mr_publish"),
            "history": state.get("history", []) or [],
            "iterations": iterations,
            "overview": overview,
            "task_markdown": task_md_preview,
        }

    def get_usage_dashboard(self, refresh: bool = False) -> dict[str, Any]:
        now = datetime.now(timezone.utc)
        now_ts = now.timestamp()
        cutoff_24h = now - timedelta(hours=24)
        cutoff_7d = now - timedelta(days=7)

        mono_now = time.monotonic()
        runners_data: dict[str, Any] = {}
        if (
            not refresh
            and self._runners_cache is not None
            and (mono_now - self._runners_cache[0]) < CACHE_TTL_SECONDS
        ):
            runners_data = self._runners_cache[1]
        else:
            try:
                runners_data = self.get_runners_status()
                self._runners_cache = (mono_now, runners_data)
            except HarnessError:
                runners_data = {}

        runners_meta_by_id = {
            r.get("id"): r
            for r in (runners_data.get("runners") or [])
            if isinstance(r, dict) and r.get("id")
        }

        def _empty_bucket() -> dict[str, Any]:
            return {
                "iterations": 0,
                "turns": 0,
                "input_tokens": 0,
                "uncached_input_tokens": 0,
                "cached_tokens": 0,
                "cache_write_tokens": 0,
                "output_tokens": 0,
                "reasoning_tokens": 0,
                "total_tokens": 0,
                "cost_usd": 0.0,
                "has_cost": False,
            }

        def _add_bucket(b: dict[str, Any], u: dict[str, Any]) -> None:
            b["iterations"] += 1
            b["turns"] += int(u.get("num_turns") or 0)
            b["input_tokens"] += u["input_tokens"]
            b["uncached_input_tokens"] += u["uncached_input_tokens"]
            b["cached_tokens"] += u["cached_tokens"]
            b["cache_write_tokens"] += u["cache_write_tokens"]
            b["output_tokens"] += u["output_tokens"]
            b["reasoning_tokens"] += u["reasoning_tokens"]
            b["total_tokens"] += u["total_tokens"]
            if u["cost_usd"] is not None:
                b["cost_usd"] += u["cost_usd"]
                b["has_cost"] = True

        def _finalize_bucket(b: dict[str, Any]) -> dict[str, Any]:
            out = dict(b)
            has_cost = out.pop("has_cost", False)
            out["cost_usd"] = round(out["cost_usd"], 4) if has_cost else None
            return out

        per_runner_totals = {"codex": _empty_bucket(), "claude": _empty_bucket()}
        per_runner_24h = {"codex": _empty_bucket(), "claude": _empty_bucket()}
        per_runner_7d = {"codex": _empty_bucket(), "claude": _empty_bucket()}
        per_runner_models: dict[str, dict[str, dict[str, Any]]] = {"codex": {}, "claude": {}}

        by_task: list[dict[str, Any]] = []
        recent_runs: list[dict[str, Any]] = []
        rate_limit_history: list[dict[str, Any]] = []

        latest_claude_rl: dict[str, Any] | None = None
        latest_claude_rl_dt: datetime | None = None
        latest_claude_cred_exp: str | None = None
        latest_claude_cred_dt: datetime | None = None
        latest_claude_telemetry: dict[str, Any] | None = None
        latest_claude_telemetry_dt: datetime | None = None

        for task_id in self._list_task_ids():
            manifest = self._task_manifest(task_id)
            run_dir = self.root / "runs" / task_id
            state = _read_json(run_dir / "state.json") or {"status": "QUEUED"}
            title = _extract_task_title(manifest["task_file"], task_id)
            raw_iterations = self._collect_task_iterations(run_dir)

            task_bucket = _empty_bucket()
            task_by_runner: dict[str, dict[str, Any]] = {}

            for it in raw_iterations:
                m = it["_metrics"]
                u = it["usage"]
                r_name = it.get("runner") if it.get("runner") in ("codex", "claude") else "codex"
                it_dt = _parse_iso_dt(it.get("updated_at") or m.get("updated_at"))

                _add_bucket(task_bucket, u)
                rb = task_by_runner.setdefault(r_name, _empty_bucket())
                _add_bucket(rb, u)

                _add_bucket(per_runner_totals[r_name], u)
                if it_dt and it_dt >= cutoff_24h:
                    _add_bucket(per_runner_24h[r_name], u)
                if it_dt and it_dt >= cutoff_7d:
                    _add_bucket(per_runner_7d[r_name], u)

                for m_key, m_val in (m.get("models") or {}).items():
                    dst = per_runner_models[r_name].setdefault(
                        m_key,
                        {
                            "model": m_key,
                            "runner": r_name,
                            "input_tokens": 0,
                            "uncached_input_tokens": 0,
                            "cached_tokens": 0,
                            "cache_write_tokens": 0,
                            "output_tokens": 0,
                            "reasoning_tokens": 0,
                            "total_tokens": 0,
                            "cost_usd": 0.0 if m_val.get("cost_usd") is not None else None,
                            "context_window": m_val.get("context_window"),
                            "max_output_tokens": m_val.get("max_output_tokens"),
                            "provider": m_val.get("provider"),
                            "cost_basis": m_val.get("cost_basis"),
                        },
                    )
                    dst["input_tokens"] += m_val["input_tokens"]
                    dst["uncached_input_tokens"] += m_val["uncached_input_tokens"]
                    dst["cached_tokens"] += m_val["cached_tokens"]
                    dst["cache_write_tokens"] += m_val["cache_write_tokens"]
                    dst["output_tokens"] += m_val["output_tokens"]
                    dst["reasoning_tokens"] += m_val["reasoning_tokens"]
                    dst["total_tokens"] += m_val["total_tokens"]
                    if isinstance(m_val.get("cost_usd"), (int, float)):
                        dst["cost_usd"] = round(
                            (dst["cost_usd"] or 0.0) + float(m_val["cost_usd"]), 4
                        )
                    if m_val.get("context_window"):
                        dst["context_window"] = m_val["context_window"]
                    if m_val.get("max_output_tokens"):
                        dst["max_output_tokens"] = m_val["max_output_tokens"]
                    if m_val.get("provider"):
                        dst["provider"] = m_val["provider"]
                    if m_val.get("cost_basis"):
                        dst["cost_basis"] = m_val["cost_basis"]

                if m.get("claude_rate_limit"):
                    rl_ev = m["claude_rate_limit"]
                    rl_dt = _parse_iso_dt(rl_ev.get("written_at") or it.get("updated_at"))
                    if latest_claude_rl is None or (
                        rl_dt is not None
                        and (latest_claude_rl_dt is None or rl_dt > latest_claude_rl_dt)
                    ):
                        latest_claude_rl = rl_ev
                        latest_claude_rl_dt = rl_dt

                if m.get("claude_telemetry"):
                    ct = m["claude_telemetry"]
                    if latest_claude_telemetry is None or (
                        it_dt is not None
                        and (latest_claude_telemetry_dt is None or it_dt > latest_claude_telemetry_dt)
                    ):
                        latest_claude_telemetry = dict(ct)
                        latest_claude_telemetry_dt = it_dt

                if m.get("credential_expires_at"):
                    cred_dt = it_dt
                    if latest_claude_cred_exp is None or (
                        cred_dt is not None
                        and (latest_claude_cred_dt is None or cred_dt > latest_claude_cred_dt)
                    ):
                        latest_claude_cred_exp = m["credential_expires_at"]
                        latest_claude_cred_dt = cred_dt

                if m.get("rate_limit_hit"):
                    hit = m["rate_limit_hit"]
                    ra = hit.get("resets_at")
                    ra_iso = _epoch_to_iso(ra) if isinstance(ra, (int, float)) else (str(ra) if ra else None)
                    rate_limit_history.append(
                        {
                            "task_id": task_id,
                            "task_title": title,
                            "iteration": it["name"],
                            "runner": r_name,
                            "model": it.get("model"),
                            "at": hit.get("at") or it.get("updated_at"),
                            "resets_at": ra_iso,
                            "kind": hit.get("kind") or "RATE_LIMITED",
                            "source": hit.get("source") or "rate-limit.json",
                        }
                    )

                if u["total_tokens"] > 0 or it.get("has_events") or isinstance(it.get("result"), dict):
                    res_obj = it.get("result") or {}
                    recent_runs.append(
                        {
                            "task_id": task_id,
                            "task_title": title,
                            "iteration": it["name"],
                            "number": it.get("number"),
                            "updated_at": it.get("updated_at"),
                            "runner": r_name,
                            "model": it.get("model"),
                            "effort": it.get("effort"),
                            "status": res_obj.get("status")
                            or ("RATE_LIMITED" if it.get("rate_limit") else None),
                            "input_tokens": u["input_tokens"],
                            "cached_tokens": u["cached_tokens"],
                            "output_tokens": u["output_tokens"],
                            "total_tokens": u["total_tokens"],
                            "cost_usd": u["cost_usd"],
                            "duration_ms": u["duration_ms"],
                        }
                    )

            fin_task = _finalize_bucket(task_bucket)
            fin_task["task_id"] = task_id
            fin_task["title"] = title
            fin_task["status"] = state.get("status", "QUEUED")
            fin_task["by_runner"] = {k: _finalize_bucket(v) for k, v in task_by_runner.items()}
            by_task.append(fin_task)

        by_task.sort(key=lambda x: (-x["total_tokens"], x["task_id"]))
        recent_runs.sort(key=lambda x: x.get("updated_at") or "", reverse=True)
        rate_limit_history.sort(key=lambda x: x.get("at") or "", reverse=True)

        snapshot_file = self.root / "runs" / "claude_quota_snapshot.json"
        snapshot = self._read_json_cached(snapshot_file)
        if isinstance(snapshot, dict):
            snap_dt = _parse_iso_dt(snapshot.get("written_at"))
            if snapshot.get("info") and (
                latest_claude_rl is None
                or (snap_dt is not None and (latest_claude_rl_dt is None or snap_dt >= latest_claude_rl_dt))
            ):
                latest_claude_rl = {
                    "info": snapshot["info"],
                    "written_at": snapshot.get("written_at"),
                }
                latest_claude_rl_dt = snap_dt
            if snapshot.get("credential_expires_at") and (
                latest_claude_cred_exp is None
                or (snap_dt is not None and (latest_claude_cred_dt is None or snap_dt >= latest_claude_cred_dt))
            ):
                latest_claude_cred_exp = snapshot["credential_expires_at"]
                latest_claude_cred_dt = snap_dt
            if isinstance(snapshot.get("telemetry"), dict) and (
                latest_claude_telemetry is None
                or (snap_dt is not None and (latest_claude_telemetry_dt is None or snap_dt >= latest_claude_telemetry_dt))
            ):
                merged_tel = dict(latest_claude_telemetry or {})
                for tk, tv in snapshot["telemetry"].items():
                    if tv is not None:
                        merged_tel[tk] = tv
                latest_claude_telemetry = merged_tel
                latest_claude_telemetry_dt = snap_dt

        codex_quota = self._read_codex_quota(force_refresh=refresh)
        claude_auth = self._read_claude_auth_status(force_refresh=refresh)

        def _build_codex_windows() -> tuple[list[dict[str, Any]], bool, str | None]:
            rmeta = runners_meta_by_id.get("codex") or {}
            cd_str = rmeta.get("cooldown_until")
            cd_dt = _parse_iso_dt(cd_str)
            cd_active = bool(cd_dt and cd_dt > now)
            windows: list[dict[str, Any]] = []

            if codex_quota:
                for key, label, field_name in (
                    ("five_hour", "5-часовое окно", "primary"),
                    ("seven_day", "Недельное окно (7 дней)", "secondary"),
                ):
                    raw_w = codex_quota.get(field_name)
                    if not isinstance(raw_w, dict):
                        continue
                    used = round(float(raw_w.get("used_percent") or 0.0), 1)
                    rem = round(max(0.0, 100.0 - used), 1)
                    resets_iso = _epoch_to_iso(raw_w.get("resets_at"))
                    resets_dt = _parse_iso_dt(resets_iso)
                    is_exp = bool(resets_dt and resets_dt <= now)
                    w_status = "expired" if is_exp else ("warning" if used >= 80 else "allowed")
                    windows.append(
                        {
                            "key": key,
                            "label": label,
                            "window_minutes": raw_w.get("window_minutes"),
                            "used_percent": used,
                            "remaining_percent": rem,
                            "resets_at": resets_iso,
                            "is_expired": is_exp,
                            "status": w_status,
                        }
                    )

            if cd_active and cd_dt is not None:
                matched = None
                for w in windows:
                    w_dt = _parse_iso_dt(w.get("resets_at"))
                    if w_dt and abs((w_dt - cd_dt).total_seconds()) <= 900:
                        matched = w
                        break
                if matched is None and windows:
                    # If cooldown is > 6h out, it aligns with the 7d window; otherwise highest-used window.
                    if (cd_dt - now).total_seconds() > 6 * 3600:
                        matched = next((w for w in windows if w["key"] == "seven_day"), None)
                    if matched is None:
                        matched = max(windows, key=lambda w: w["used_percent"])
                if matched is not None:
                    matched["used_percent"] = 100.0
                    matched["remaining_percent"] = 0.0
                    matched["status"] = "cooldown"
                    matched["is_expired"] = False
                    if not matched.get("resets_at") or (_parse_iso_dt(matched["resets_at"]) or cd_dt) < cd_dt:
                        matched["resets_at"] = cd_dt.isoformat()
                else:
                    windows.append(
                        {
                            "key": "cooldown",
                            "label": "Ограничение тарифа",
                            "window_minutes": None,
                            "used_percent": 100.0,
                            "remaining_percent": 0.0,
                            "resets_at": cd_dt.isoformat(),
                            "is_expired": False,
                            "status": "cooldown",
                        }
                    )

            return windows, cd_active, cd_dt.isoformat() if cd_dt else None

        def _build_claude_windows() -> tuple[list[dict[str, Any]], bool, str | None]:
            rmeta = runners_meta_by_id.get("claude") or {}
            cd_str = rmeta.get("cooldown_until")
            cd_dt = _parse_iso_dt(cd_str)
            cd_active = bool(cd_dt and cd_dt > now)
            windows: list[dict[str, Any]] = []

            info = (latest_claude_rl or {}).get("info") or {}
            unified = info.get("unifiedWindows")
            known_windows = {
                "five_hour": ("5-часовое окно", 300),
                "seven_day": ("Недельное окно (7 дней)", 10080),
                "seven_day_opus": ("Недельное окно Opus (7 дней)", 10080),
                "seven_day_sonnet": ("Недельное окно Sonnet (7 дней)", 10080),
                "seven_day_oauth_apps": ("Недельное окно OAuth (7 дней)", 10080),
                "seven_day_cowork": ("Недельное окно Cowork (7 дней)", 10080),
                "overage": ("Дополнительный расход (Overage)", None),
            }

            def _append_claude_window(w_key: str, raw_w: dict[str, Any]) -> None:
                label, default_min = known_windows.get(
                    w_key, (w_key.replace("_", " "), None)
                )
                util = float(raw_w.get("utilization") or 0.0)
                used = round(max(0.0, min(100.0, util * 100.0)), 1)
                rem = round(max(0.0, 100.0 - used), 1)
                resets_iso = _epoch_to_iso(raw_w.get("resetsAt") or raw_w.get("resets_at"))
                resets_dt = _parse_iso_dt(resets_iso)
                is_exp = bool(resets_dt and resets_dt <= now)
                raw_status = str(raw_w.get("status") or info.get("status") or "allowed")
                w_status = "expired" if is_exp else raw_status
                windows.append(
                    {
                        "key": w_key,
                        "label": label,
                        "window_minutes": default_min,
                        "used_percent": used,
                        "remaining_percent": rem,
                        "resets_at": resets_iso,
                        "is_expired": is_exp,
                        "status": w_status,
                    }
                )

            if isinstance(unified, dict) and unified:
                ordered_keys = [k for k in ("five_hour", "seven_day") if k in unified]
                ordered_keys += sorted(k for k in unified.keys() if k not in ("five_hour", "seven_day"))
                for key in ordered_keys:
                    raw_w = unified.get(key)
                    if isinstance(raw_w, dict):
                        _append_claude_window(key, raw_w)

                scopes = info.get("usageScopes")
                if isinstance(scopes, dict):
                    seen_keys = {w["key"] for w in windows}
                    flat_scopes: dict[str, Any] = {}
                    for sk, sv in scopes.items():
                        if sk == "others" and isinstance(sv, dict):
                            flat_scopes.update(sv)
                        elif isinstance(sv, dict):
                            flat_scopes[sk] = sv
                    for sk, sv in sorted(flat_scopes.items()):
                        if sk not in seen_keys and isinstance(sv, dict) and (
                            "utilization" in sv or "resetsAt" in sv or "resets_at" in sv
                        ):
                            _append_claude_window(sk, sv)
                            seen_keys.add(sk)
            elif info:
                resets_iso = _epoch_to_iso(info.get("resetsAt") or info.get("resets_at"))
                resets_dt = _parse_iso_dt(resets_iso)
                is_exp = bool(resets_dt and resets_dt <= now)
                raw_status = str(info.get("status") or "allowed")
                windows.append(
                    {
                        "key": str(info.get("rateLimitType") or "five_hour"),
                        "label": "Текущее окно",
                        "window_minutes": None,
                        "used_percent": 100.0 if raw_status == "rejected" else 0.0,
                        "remaining_percent": 0.0 if raw_status == "rejected" else 100.0,
                        "resets_at": resets_iso,
                        "is_expired": is_exp,
                        "status": "expired" if is_exp else raw_status,
                    }
                )

            if cd_active and cd_dt is not None:
                if windows:
                    target = max(windows, key=lambda w: w["used_percent"])
                    target["used_percent"] = 100.0
                    target["remaining_percent"] = 0.0
                    target["status"] = "cooldown"
                    target["is_expired"] = False
                    target["resets_at"] = cd_dt.isoformat()
                else:
                    windows.append(
                        {
                            "key": "cooldown",
                            "label": "Ограничение тарифа",
                            "window_minutes": None,
                            "used_percent": 100.0,
                            "remaining_percent": 0.0,
                            "resets_at": cd_dt.isoformat(),
                            "is_expired": False,
                            "status": "cooldown",
                        }
                    )

            return windows, cd_active, cd_dt.isoformat() if cd_dt else None

        codex_windows, codex_cd_active, codex_cd_iso = _build_codex_windows()
        claude_windows, claude_cd_active, claude_cd_iso = _build_claude_windows()

        codex_meta = runners_meta_by_id.get("codex") or {}
        claude_meta = runners_meta_by_id.get("claude") or {}
        claude_info = (latest_claude_rl or {}).get("info") or {}
        claude_models_list = sorted(
            per_runner_models["claude"].values(),
            key=lambda x: -x["total_tokens"],
        )
        claude_sub = (claude_auth or {}).get("subscription_type")
        sub_map = {
            "team": "Claude Team",
            "pro": "Claude Pro",
            "max": "Claude Max",
            "enterprise": "Claude Enterprise",
        }
        claude_plan = (
            sub_map.get(str(claude_sub).lower(), f"Claude {claude_sub}")
            if claude_sub
            else ("Claude Team" if claude_info else None)
        )
        first_ctx = next(
            (m.get("context_window") for m in claude_models_list if m.get("context_window")),
            None,
        ) or (latest_claude_telemetry or {}).get("context_window")
        first_max_out = next(
            (m.get("max_output_tokens") for m in claude_models_list if m.get("max_output_tokens")),
            None,
        ) or (latest_claude_telemetry or {}).get("max_output_tokens")
        claude_tel_out = None
        if latest_claude_telemetry or claude_info or first_ctx or first_max_out:
            claude_tel_out = dict(latest_claude_telemetry or {})
            if first_ctx:
                claude_tel_out["context_window"] = first_ctx
            if first_max_out:
                claude_tel_out["max_output_tokens"] = first_max_out
            if claude_info.get("rateLimitType"):
                claude_tel_out["active_rate_limit_type"] = claude_info.get("rateLimitType")
            if claude_info.get("status"):
                claude_tel_out["rate_limit_status"] = claude_info.get("status")

        runners_out = {
            "codex": {
                "id": "codex",
                "label": codex_meta.get("label") or "Codex",
                "installed": codex_meta.get("installed", True),
                "authenticated": codex_meta.get("authenticated", True),
                "auth_error": codex_meta.get("auth_error"),
                "plan_type": (codex_quota or {}).get("plan_type"),
                "credits": (codex_quota or {}).get("credits"),
                "context_window": (codex_quota or {}).get("context_window"),
                "measured_at": (codex_quota or {}).get("measured_at"),
                "cooldown_active": codex_cd_active,
                "cooldown_until": codex_cd_iso,
                "cooldown_task_id": codex_meta.get("cooldown_task_id"),
                "windows": codex_windows,
                "totals": _finalize_bucket(per_runner_totals["codex"]),
                "last_24h": _finalize_bucket(per_runner_24h["codex"]),
                "last_7d": _finalize_bucket(per_runner_7d["codex"]),
                "models": sorted(
                    per_runner_models["codex"].values(),
                    key=lambda x: -x["total_tokens"],
                ),
            },
            "claude": {
                "id": "claude",
                "label": claude_meta.get("label") or "Claude Code",
                "installed": claude_meta.get("installed", True),
                "authenticated": claude_meta.get("authenticated", True),
                "auth_error": claude_meta.get("auth_error"),
                "plan_type": claude_plan,
                "account": claude_auth,
                "context_window": first_ctx,
                "overage_status": claude_info.get("overageStatus"),
                "overage_disabled_reason": claude_info.get("overageDisabledReason"),
                "is_using_overage": claude_info.get("isUsingOverage"),
                "credential_expires_at": latest_claude_cred_exp
                or (claude_auth or {}).get("login_expires_at"),
                "measured_at": (latest_claude_rl or {}).get("written_at"),
                "cooldown_active": claude_cd_active,
                "cooldown_until": claude_cd_iso,
                "cooldown_task_id": claude_meta.get("cooldown_task_id"),
                "windows": claude_windows,
                "telemetry": claude_tel_out,
                "totals": _finalize_bucket(per_runner_totals["claude"]),
                "last_24h": _finalize_bucket(per_runner_24h["claude"]),
                "last_7d": _finalize_bucket(per_runner_7d["claude"]),
                "models": claude_models_list,
            },
        }

        grand_total = _empty_bucket()
        grand_24h = 0
        grand_7d = 0
        for rname in ("codex", "claude"):
            rt = per_runner_totals[rname]
            grand_total["iterations"] += rt["iterations"]
            grand_total["turns"] += rt["turns"]
            grand_total["input_tokens"] += rt["input_tokens"]
            grand_total["uncached_input_tokens"] += rt["uncached_input_tokens"]
            grand_total["cached_tokens"] += rt["cached_tokens"]
            grand_total["cache_write_tokens"] += rt["cache_write_tokens"]
            grand_total["output_tokens"] += rt["output_tokens"]
            grand_total["reasoning_tokens"] += rt["reasoning_tokens"]
            grand_total["total_tokens"] += rt["total_tokens"]
            if rt["has_cost"]:
                grand_total["cost_usd"] += rt["cost_usd"]
                grand_total["has_cost"] = True
            grand_24h += per_runner_24h[rname]["total_tokens"]
            grand_7d += per_runner_7d[rname]["total_tokens"]

        fin_grand = _finalize_bucket(grand_total)
        in_tok = fin_grand["input_tokens"]
        fin_grand["cache_hit_ratio"] = (
            round(fin_grand["cached_tokens"] / in_tok, 4) if in_tok > 0 else 0.0
        )
        fin_grand["last_24h_tokens"] = grand_24h
        fin_grand["last_7d_tokens"] = grand_7d

        return {
            "generated_at": now.isoformat(),
            "default_runner": runners_data.get("default_runner", "codex"),
            "runners": runners_out,
            "totals": fin_grand,
            "by_task": by_task,
            "recent_runs": recent_runs[:30],
            "rate_limit_history": rate_limit_history[:20],
        }

    def _run_agent_ro(self, cmd: list[str], timeout: int = 15) -> subprocess.CompletedProcess[str]:
        full_cmd = [
            "/usr/bin/sudo",
            "-n",
            "-H",
            "-u",
            "voxspire-agent",
            "/usr/bin/env",
            "-i",
            f"HOME={self.workspace_root.parent}",
            "PATH=/usr/bin:/bin",
            *cmd,
        ]
        return subprocess.run(
            full_cmd,
            capture_output=True,
            text=True,
            timeout=timeout,
            check=False,
        )

    def list_and_read_reports(
        self, task_id: str, selected_path: str | None = None
    ) -> dict[str, Any]:
        manifest = self._task_manifest(task_id)
        ws = manifest["workspace"]

        find_tests = self._run_agent_ro(
            ["/usr/bin/find", str(ws / "tests"), "-maxdepth", "2", "-type", "f", "-name", "*.md"]
        )
        find_root = self._run_agent_ro(
            ["/usr/bin/find", str(ws), "-maxdepth", "1", "-type", "f", "-iname", "*report*.md"]
        )
        files_set: set[str] = set()
        for res in (find_tests, find_root):
            if res.returncode == 0:
                for line in res.stdout.splitlines():
                    line = line.strip()
                    if line.startswith(str(ws) + "/"):
                        files_set.add(line[len(str(ws)) + 1 :])

        # Prioritize *harness-report*, then *report*, then other *.md
        files = sorted(
            files_set,
            key=lambda p: (
                0 if "harness-report" in p.lower() else (1 if "report" in p.lower() else 2),
                p,
            ),
        )

        target = selected_path
        if target:
            if ".." in Path(target).parts or target.startswith("/") or not target.endswith(".md"):
                raise HarnessError("Invalid report path", status_code=400)
            if target not in files:
                raise HarnessError("Report not found", status_code=404)
        elif files:
            target = files[0]

        content = ""
        truncated = False
        if target:
            cat_res = self._run_agent_ro(["/bin/cat", str(ws / target)])
            if cat_res.returncode != 0:
                raise HarnessError(
                    f"Failed to read report: {cat_res.stderr.strip()}",
                    status_code=500,
                )
            content = redact_secrets(cat_res.stdout)
            if len(content) > MAX_REPORT_CHARS:
                content = content[:MAX_REPORT_CHARS] + "\n\n... [TRUNCATED]"
                truncated = True

        return {
            "task_id": task_id,
            "files": files,
            "selected": target,
            "content": content,
            "truncated": truncated,
        }

    def read_report_for_download(
        self, task_id: str, selected_path: str | None = None
    ) -> tuple[str, str]:
        """Return (filename, full_redacted_markdown) for a workspace report."""
        manifest = self._task_manifest(task_id)
        ws = manifest["workspace"]

        find_tests = self._run_agent_ro(
            ["/usr/bin/find", str(ws / "tests"), "-maxdepth", "2", "-type", "f", "-name", "*.md"]
        )
        find_root = self._run_agent_ro(
            ["/usr/bin/find", str(ws), "-maxdepth", "1", "-type", "f", "-iname", "*report*.md"]
        )
        files_set: set[str] = set()
        for res in (find_tests, find_root):
            if res.returncode == 0:
                for line in res.stdout.splitlines():
                    line = line.strip()
                    if line.startswith(str(ws) + "/"):
                        files_set.add(line[len(str(ws)) + 1 :])

        files = sorted(
            files_set,
            key=lambda p: (
                0 if "harness-report" in p.lower() else (1 if "report" in p.lower() else 2),
                p,
            ),
        )

        target = selected_path
        if target:
            if ".." in Path(target).parts or target.startswith("/") or not target.endswith(".md"):
                raise HarnessError("Invalid report path", status_code=400)
            if target not in files:
                raise HarnessError("Report not found", status_code=404)
        elif files:
            target = files[0]
        else:
            raise HarnessError("No reports available", status_code=404)

        cat_res = self._run_agent_ro(["/bin/cat", str(ws / target)])
        if cat_res.returncode != 0:
            raise HarnessError(
                f"Failed to read report: {cat_res.stderr.strip()}",
                status_code=500,
            )
        filename = Path(target).name
        return filename, redact_secrets(cat_res.stdout)

    def get_git_info(self, task_id: str) -> dict[str, Any]:
        manifest = self._task_manifest(task_id)
        ws = manifest["workspace"]
        git_base = ["/usr/bin/git", "-C", str(ws)]

        status_res = self._run_agent_ro(git_base + ["status", "--short"])
        log_res = self._run_agent_ro(git_base + ["log", "-n", "5", "--oneline"])
        diff_stat_res = self._run_agent_ro(git_base + ["diff", "--stat"])
        diff_res = self._run_agent_ro(git_base + ["diff", "--no-color"], timeout=25)

        raw_diff = redact_secrets(diff_res.stdout or "")
        truncated = False
        if len(raw_diff) > MAX_DIFF_CHARS:
            raw_diff = raw_diff[:MAX_DIFF_CHARS] + "\n\n... [DIFF TRUNCATED]"
            truncated = True

        return {
            "task_id": task_id,
            "workspace": str(ws),
            "status": redact_secrets(status_res.stdout or ""),
            "recent_commits": redact_secrets(log_res.stdout or ""),
            "diff_stat": redact_secrets(diff_stat_res.stdout or ""),
            "diff": raw_diff,
            "truncated": truncated,
            "error": (status_res.stderr or diff_res.stderr or "").strip() or None,
        }

    def answer_question(
        self, task_id: str, question_id: str, answer_text: str
    ) -> dict[str, Any]:
        validate_task_id(task_id)
        if not question_id or not re.fullmatch(r"[a-zA-Z0-9_.:-]{1,128}", question_id):
            raise HarnessError("Invalid question_id", status_code=400)
        cleaned = answer_text.strip()
        if not cleaned:
            raise HarnessError("Answer text must not be empty", status_code=400)

        res = subprocess.run(
            [
                sys.executable,
                str(self.root / "scripts" / "supervisor.py"),
                "--task-id",
                task_id,
                "answer",
                question_id,
                "--answer-stdin",
            ],
            input=cleaned,
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode != 0:
            if "A different answer is already pending" in res.stderr:
                raise HarnessError("Другой ответ уже сохранён и ожидает применения.", 409)
            if "Unknown open question" in res.stderr:
                raise HarnessError("Вопрос уже закрыт или изменился. Обновите задачу.", 409)
            raise HarnessError((res.stderr or res.stdout or "Failed to submit answer").strip())
        return {
            "ok": True,
            "task_id": task_id,
            "question_id": question_id,
            "pending": "ANSWER QUEUED:" in res.stdout,
            "output": res.stdout.strip(),
        }

    def resolve_approval(
        self, task_id: str, note: str, expected_iteration: int | None = None
    ) -> dict[str, Any]:
        validate_task_id(task_id)
        self._task_manifest(task_id)
        cleaned = (note or "").strip()
        problem = approval_note_problem(cleaned)
        if problem:
            raise HarnessError(problem, status_code=400)
        state = _read_json(self.root / "runs" / task_id / "state.json") or {}
        if state.get("status") != "WAITING_FOR_APPROVAL":
            raise HarnessError(
                f"Задача сейчас в статусе {state.get('status') or 'UNKNOWN'}, а не WAITING_FOR_APPROVAL.",
                status_code=409,
            )
        iteration = expected_iteration if expected_iteration is not None else state.get("iteration")
        if not isinstance(iteration, int):
            raise HarnessError("Не удалось определить номер итерации задачи.", status_code=409)
        res = subprocess.run(
            [
                sys.executable,
                str(self.root / "scripts" / "supervisor.py"),
                "--task-id",
                task_id,
                "resolve-approval",
                "--expected-iteration",
                str(iteration),
                "--operator-note",
                cleaned,
            ],
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode != 0:
            msg = (res.stderr or res.stdout or "Failed to resolve approval").strip()
            raise HarnessError(msg, status_code=409)
        return {
            "ok": True,
            "action": "resolve_approval",
            "task_id": task_id,
            "iteration": iteration,
            "output": res.stdout.strip(),
        }

    def resume_paused(
        self, task_id: str, note: str | None = None, expected_iteration: int | None = None
    ) -> dict[str, Any]:
        validate_task_id(task_id)
        self._task_manifest(task_id)
        state = _read_json(self.root / "runs" / task_id / "state.json") or {}
        if state.get("status") not in {"ITERATION_LIMIT", "NO_PROGRESS"}:
            raise HarnessError(
                f"Возобновление доступно только для ITERATION_LIMIT и NO_PROGRESS (сейчас: {state.get('status') or 'UNKNOWN'}).",
                status_code=409,
            )
        iteration = expected_iteration if expected_iteration is not None else state.get("iteration")
        if not isinstance(iteration, int):
            raise HarnessError("Не удалось определить номер итерации задачи.", status_code=409)
        cmd = [
            sys.executable,
            str(self.root / "scripts" / "supervisor.py"),
            "--task-id",
            task_id,
            "resume-paused",
            "--expected-iteration",
            str(iteration),
        ]
        cleaned = (note or "").strip()
        if cleaned:
            cmd.extend(["--operator-note", cleaned])
        res = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode != 0:
            msg = (res.stderr or res.stdout or "Failed to resume paused task").strip()
            raise HarnessError(msg, status_code=409)
        return {
            "ok": True,
            "action": "resume_paused",
            "task_id": task_id,
            "iteration": iteration,
            "output": res.stdout.strip(),
        }

    def publish_mr(self, task_id: str) -> dict[str, Any]:
        validate_task_id(task_id)
        self._task_manifest(task_id)
        run_dir = self.root / "runs" / task_id
        state = _read_json(run_dir / "state.json") or {}
        if state.get("status") in {"RUNNING", "QUEUED"}:
            raise HarnessError(
                f"Нельзя подготовить MR в статусе {state.get('status')}. Дождитесь завершения итерации.",
                status_code=409,
            )
        if _is_lock_held(run_dir / "supervisor.lock"):
            raise HarnessError("Задача сейчас выполняется.", status_code=409)
        try:
            res = subprocess.run(
                [
                    sys.executable,
                    str(self.root / "scripts" / "supervisor.py"),
                    "--task-id",
                    task_id,
                    "publish-mr",
                ],
                capture_output=True,
                text=True,
                timeout=240,
                check=False,
            )
        except subprocess.TimeoutExpired as exc:
            raise HarnessError("Тайм-аут подготовки MR (более 4 минут).", status_code=504) from exc
        if res.returncode != 0:
            msg = redact_secrets(
                (res.stderr or res.stdout or "Failed to publish MR").strip()
            )
            raise HarnessError(msg, status_code=409)
        updated_state = _read_json(run_dir / "state.json") or {}
        return {
            "ok": True,
            "action": "publish_mr",
            "task_id": task_id,
            "merge_requests": updated_state.get("merge_requests") or [],
            "mr_publish": updated_state.get("mr_publish"),
            "output": redact_secrets(res.stdout.strip()),
        }

    def start_watch(self, task_id: str) -> dict[str, Any]:
        validate_task_id(task_id)
        self._task_manifest(task_id)
        active = [p for p in _find_harness_processes() if p.get("task_id") == task_id]
        if active:
            raise HarnessError(
                f"Process already running for {task_id} (PID {active[0]['pid']})",
                status_code=409,
            )

        logs_dir = self.root / "logs"
        logs_dir.mkdir(parents=True, exist_ok=True)
        log_path = logs_dir / f"supervisor-watch-{task_id}.log"
        pid_path = logs_dir / f"supervisor-watch-{task_id}.pid"

        log_f = log_path.open("a", encoding="utf-8")
        proc = subprocess.Popen(
            [
                sys.executable,
                str(self.root / "scripts" / "supervisor.py"),
                "--task-id",
                task_id,
                "watch",
            ],
            stdout=log_f,
            stderr=subprocess.STDOUT,
            start_new_session=True,
            close_fds=True,
        )
        log_f.close()
        pid_path.write_text(f"{proc.pid}\n", encoding="utf-8")
        return {
            "ok": True,
            "action": "watch",
            "task_id": task_id,
            "pid": proc.pid,
            "log_file": str(log_path),
        }

    def trigger_tick(self) -> dict[str, Any]:
        if _is_lock_held(self.root / "runs" / "execution.lock"):
            raise HarnessError("execution.lock is currently held", status_code=409)

        logs_dir = self.root / "logs"
        logs_dir.mkdir(parents=True, exist_ok=True)
        log_path = logs_dir / "supervisor-tick.log"
        pid_path = logs_dir / "supervisor-tick.pid"

        log_f = log_path.open("a", encoding="utf-8")
        proc = subprocess.Popen(
            [
                sys.executable,
                str(self.root / "scripts" / "task_queue.py"),
                "tick",
            ],
            stdout=log_f,
            stderr=subprocess.STDOUT,
            start_new_session=True,
            close_fds=True,
        )
        log_f.close()
        pid_path.write_text(f"{proc.pid}\n", encoding="utf-8")
        return {
            "ok": True,
            "action": "tick",
            "pid": proc.pid,
            "log_file": str(log_path),
        }

    def stop_process(self, task_id: str | None, confirm: bool) -> dict[str, Any]:
        if not confirm:
            raise HarnessError(
                "Confirmation required to stop active process", status_code=400
            )
        if task_id:
            validate_task_id(task_id)
        procs = _find_harness_processes()
        targets = (
            [p for p in procs if p.get("task_id") == task_id]
            if task_id
            else procs
        )
        if not targets:
            raise HarnessError("No matching active harness process found", status_code=404)

        stopped: list[int] = []
        for p in targets:
            try:
                os.kill(p["pid"], signal.SIGTERM)
                stopped.append(p["pid"])
            except ProcessLookupError:
                continue
        return {"ok": True, "stopped_pids": stopped}

    def resolve_stream_files(
        self, task_id: str, iteration: int | None = None
    ) -> tuple[Path | None, Path | None]:
        validate_task_id(task_id)
        run_dir = self.root / "runs" / task_id
        events_path: Path | None = None

        if iteration is not None:
            cand = run_dir / f"iteration-{iteration:03d}" / "events.jsonl"
            if cand.exists():
                events_path = cand
        else:
            iter_dirs = sorted(run_dir.glob("iteration-*")) if run_dir.exists() else []
            for d in reversed(iter_dirs):
                cand = d / "events.jsonl"
                if cand.exists():
                    events_path = cand
                    break

        watch_log = self.root / "logs" / f"supervisor-watch-{task_id}.log"
        tick_log = self.root / "logs" / "supervisor-tick.log"
        log_path = watch_log if watch_log.exists() else (tick_log if tick_log.exists() else None)
        return events_path, log_path

    def list_workspaces(self) -> list[str]:
        res = self._run_agent_ro(["/bin/ls", "-1", str(self.workspace_root)])
        if res.returncode != 0:
            return []
        return sorted(
            line.strip()
            for line in res.stdout.splitlines()
            if line.strip() and TASK_ID_RE.fullmatch(line.strip())
        )

    def get_runners_status(self) -> dict[str, Any]:
        res = subprocess.run(
            [
                sys.executable,
                str(self.root / "scripts" / "task_queue.py"),
                "runners",
            ],
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode != 0:
            raise HarnessError(
                (res.stderr or res.stdout or "Failed to get runners status").strip(),
                status_code=500,
            )
        return json.loads(res.stdout)

    def set_default_runner(
        self, runner: str, model: str | None = None, effort: str | None = None
    ) -> dict[str, Any]:
        cmd = [
            sys.executable,
            str(self.root / "scripts" / "task_queue.py"),
            "set-runner",
            runner,
            "--model",
            model or "default",
            "--effort",
            effort or "default",
        ]
        res = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode != 0:
            raise HarnessError(
                (res.stderr or res.stdout or "Failed to set default runner").strip(),
                status_code=400,
            )
        return self.get_runners_status()

    def set_task_runner(
        self,
        task_id: str,
        runner: str | None = None,
        model: str | None = None,
        effort: str | None = None,
    ) -> dict[str, Any]:
        validate_task_id(task_id)
        self._task_manifest(task_id)
        cmd = [
            sys.executable,
            str(self.root / "scripts" / "task_queue.py"),
            "set-task-runner",
            task_id,
            runner or "default",
            "--model",
            model or "default",
            "--effort",
            effort or "default",
        ]
        res = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=20,
            check=False,
        )
        if res.returncode != 0:
            raise HarnessError(
                (res.stderr or res.stdout or "Failed to set task runner").strip(),
                status_code=400,
            )
        return self.get_task_detail(task_id)

    def create_task(
        self,
        task_id: str,
        task_markdown: str,
        workspace_mode: str = "clone_from",
        source_workspace: str | None = None,
        runner: str | None = None,
        model: str | None = None,
        effort: str | None = None,
    ) -> dict[str, Any]:
        validate_task_id(task_id)
        if task_id == "pilot-001":
            raise HarnessError("Reserved task ID: pilot-001", status_code=400)
        if not task_markdown.strip():
            raise HarnessError("Task markdown must not be empty", status_code=400)

        if (
            (self.root / "tasks" / f"{task_id}.md").exists()
            or (self.root / "tasks" / f"{task_id}.json").exists()
            or (self.root / "runs" / task_id).exists()
        ):
            raise HarnessError(f"Task {task_id} already exists", status_code=409)

        target_ws = self.workspace_root / task_id
        if workspace_mode == "clone_from":
            if not source_workspace:
                raise HarnessError("source_workspace is required for clone_from", status_code=400)
            validate_task_id(source_workspace)
            src_ws = self.workspace_root / source_workspace

            exists_res = self._run_agent_ro(["/usr/bin/test", "-e", str(target_ws)])
            if exists_res.returncode == 0:
                raise HarnessError(
                    f"Workspace {target_ws} already exists", status_code=409
                )

            clone_res = self._run_agent_ro(
                [
                    "/usr/bin/git",
                    "clone",
                    "--no-hardlinks",
                    str(src_ws),
                    str(target_ws),
                ],
                timeout=120,
            )
            if clone_res.returncode != 0:
                raise HarnessError(
                    f"Failed to clone workspace: {(clone_res.stderr or clone_res.stdout).strip()}",
                    status_code=500,
                )

            # task_queue.py requires no git remotes in the task workspace
            self._run_agent_ro(
                ["/usr/bin/git", "-C", str(target_ws), "remote", "remove", "origin"]
            )
        elif workspace_mode != "existing":
            raise HarnessError(f"Unsupported workspace_mode: {workspace_mode}", status_code=400)

        tmp_path: str | None = None
        try:
            with tempfile.NamedTemporaryFile(
                mode="w",
                encoding="utf-8",
                suffix=".md",
                delete=False,
            ) as tmp:
                tmp.write(task_markdown)
                tmp_path = tmp.name

            add_cmd = [
                sys.executable,
                str(self.root / "scripts" / "task_queue.py"),
                "add",
                task_id,
                tmp_path,
            ]
            if runner:
                add_cmd += ["--runner", runner]
            if model:
                add_cmd += ["--model", model]
            if effort:
                add_cmd += ["--effort", effort]

            add_res = subprocess.run(
                add_cmd,
                capture_output=True,
                text=True,
                timeout=30,
                check=False,
            )
            if add_res.returncode != 0:
                raise HarnessError(
                    (add_res.stderr or add_res.stdout or "task_queue.py add failed").strip(),
                    status_code=400,
                )
            return {
                "ok": True,
                "task_id": task_id,
                "output": add_res.stdout.strip(),
            }
        finally:
            if tmp_path and os.path.exists(tmp_path):
                os.unlink(tmp_path)
