"""Unit tests for task overview, completed/planned aggregation, and AI token/quota dashboard."""
import json
import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace

base = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(base / "backend"), str(base.parent / "harness-queue/tests")]
import test_switch
from app.harness_service import HarnessService, _extract_task_title


class UsageAndOverviewTest(unittest.TestCase):
    def setUp(self):
        self.fixture = test_switch.QueueTest()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        # In test_switch, root is tmpdir, workspace is tmpdir/workspace, so home is tmpdir.
        self.home = self.fixture.root
        self.service = HarnessService(
            SimpleNamespace(
                harness_root=self.fixture.root,
                workspace_root=self.fixture.root / "workspace",
            )
        )

    def _write_task(self, task_id: str, md_text: str, status: str = "NO_PROGRESS") -> Path:
        tasks_dir = self.fixture.root / "tasks"
        tasks_dir.mkdir(parents=True, exist_ok=True)
        md_path = tasks_dir / f"{task_id}.md"
        md_path.write_text(md_text, encoding="utf-8")
        (tasks_dir / f"{task_id}.json").write_text(
            json.dumps({"id": task_id, "profile": "manual", "created_at": "2026-12-14T10:00:00+00:00"}),
            encoding="utf-8",
        )
        run_dir = self.fixture.root / "runs" / task_id
        run_dir.mkdir(parents=True, exist_ok=True)
        (run_dir / "state.json").write_text(
            json.dumps({"task_id": task_id, "status": status, "iteration": 2, "questions": [], "answers": {}}),
            encoding="utf-8",
        )
        return run_dir

    def test_extract_title_and_overview_history(self):
        run_dir = self._write_task(
            "demo-task",
            "# Задание Harness: Ускорить EAV и геометрию\n\nТекст плана.\n",
            status="NO_PROGRESS",
        )
        iter1 = run_dir / "iteration-001"
        iter1.mkdir()
        (iter1 / "result.json").write_text(
            json.dumps(
                {
                    "status": "CONTINUE",
                    "summary": "Первый шаг сделан",
                    "completed": ["Добавлены миграции", "Создан индекс"],
                    "remaining": ["Сделать фронтенд", "Запустить тесты"],
                    "changed_files": ["migrations/001.sql"],
                    "tests": [{"name": "sql", "status": "PASS"}],
                    "next_step": "Сделать фронтенд",
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )
        iter2 = run_dir / "iteration-002"
        iter2.mkdir()
        (iter2 / "result.json").write_text(
            json.dumps(
                {
                    "status": "READY_FOR_REVIEW",
                    "summary": "Финальная сводка для review",
                    "completed": ["Сделан фронтенд", "Создан индекс"],
                    "remaining": ["Браузерная проверка на dev"],
                    "changed_files": ["migrations/001.sql", "frontend/scene.ts"],
                    "tests": [
                        {"name": "unit", "status": "PASS"},
                        {"name": "tsc", "status": "FAIL"},
                        {"name": "e2e", "status": "NOT_RUN"},
                    ],
                    "next_step": "Проверить в dev",
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )

        title = _extract_task_title(self.fixture.root / "tasks" / "demo-task.md", "demo-task")
        self.assertEqual(title, "Ускорить EAV и геометрию")

        tasks = self.service.list_tasks()["tasks"]
        item = next(t for t in tasks if t["id"] == "demo-task")
        self.assertEqual(item["title"], "Ускорить EAV и геометрию")
        self.assertEqual(item["latest_summary"], "Финальная сводка для review")
        self.assertEqual(item["total_completed_count"], 3)
        self.assertEqual(item["remaining_count"], 1)
        self.assertEqual(item["tests_summary"]["pass"], 1)
        self.assertEqual(item["tests_summary"]["fail"], 1)
        self.assertEqual(item["tests_summary"]["not_run"], 1)

        detail = self.service.get_task_detail("demo-task")
        ov = detail["overview"]
        self.assertEqual(ov["completed_latest"], ["Сделан фронтенд", "Создан индекс"])
        self.assertEqual(len(ov["completed_history"]), 1)
        self.assertEqual(ov["completed_history"][0]["item"], "Добавлены миграции")
        self.assertEqual(ov["changed_files"], ["migrations/001.sql", "frontend/scene.ts"])
        self.assertEqual(len(ov["timeline"]), 2)
        self.assertEqual(ov["timeline"][0]["name"], "iteration-002")

    def test_usage_dashboard_codex_and_claude_tokens_and_quotas(self):
        run_dir = self._write_task("usage-task", "# Тестовая задача\n", status="RATE_LIMITED")

        # Iteration 1: Codex turn.completed (input_tokens=1000 includes cached=800) + rate-limit.json
        iter1 = run_dir / "iteration-001"
        iter1.mkdir()
        (iter1 / "runner.json").write_text(json.dumps({"runner": "codex"}), encoding="utf-8")
        (iter1 / "events.jsonl").write_text(
            json.dumps(
                {
                    "type": "turn.completed",
                    "usage": {
                        "input_tokens": 1000,
                        "cached_input_tokens": 800,
                        "cache_write_input_tokens": 0,
                        "output_tokens": 150,
                        "reasoning_output_tokens": 50,
                    },
                }
            )
            + "\n",
            encoding="utf-8",
        )
        (iter1 / "rate-limit.json").write_text(
            json.dumps({"kind": "RATE_LIMITED", "resets_at": 1798031100.0}),
            encoding="utf-8",
        )

        # Iteration 2: Claude Code result (uncached=10, cache_read=500, cache_creation=100, output=40) + rate_limit_event
        iter2 = run_dir / "iteration-002"
        iter2.mkdir()
        (iter2 / "runner.json").write_text(
            json.dumps({"runner": "claude", "model": "opus", "effort": "medium"}),
            encoding="utf-8",
        )
        future_reset = int((datetime.now(timezone.utc) + timedelta(hours=3)).timestamp())
        past_reset = int((datetime.now(timezone.utc) - timedelta(hours=2)).timestamp())
        (iter2 / "events.jsonl").write_text(
            "\n".join(
                [
                    json.dumps(
                        {
                            "type": "rate_limit_event",
                            "written_at": datetime.now(timezone.utc).isoformat(),
                            "rate_limit_info": {
                                "status": "allowed",
                                "overageStatus": "rejected",
                                "overageDisabledReason": "org_level_disabled",
                                "isUsingOverage": False,
                                "unifiedWindows": {
                                    "five_hour": {"utilization": 0.12, "resetsAt": future_reset, "status": "allowed"},
                                    "seven_day": {"utilization": 0.04, "resetsAt": future_reset + 86400, "status": "allowed"},
                                },
                            },
                        }
                    ),
                    json.dumps(
                        {
                            "type": "result",
                            "subtype": "success",
                            "is_error": False,
                            "duration_ms": 4200,
                            "num_turns": 3,
                            "total_cost_usd": 0.25,
                            "credential_expires_at": "2027-01-16T00:00:00Z",
                            "usage": {
                                "input_tokens": 10,
                                "cache_read_input_tokens": 500,
                                "cache_creation_input_tokens": 100,
                                "output_tokens": 40,
                            },
                            "modelUsage": {
                                "claude-opus-5-5": {
                                    "inputTokens": 10,
                                    "cacheReadInputTokens": 500,
                                    "cacheCreationInputTokens": 100,
                                    "outputTokens": 40,
                                    "costUSD": 0.25,
                                    "contextWindow": 1000000,
                                    "canonicalModel": "claude-opus-5-5",
                                }
                            },
                        }
                    ),
                ]
            )
            + "\n",
            encoding="utf-8",
        )

        # Codex rollout file with a valid codex window followed by a trailing null-window 'premium' entry
        sess_dir = self.home / ".codex" / "sessions" / "2026" / "12" / "17"
        sess_dir.mkdir(parents=True, exist_ok=True)
        (sess_dir / "rollout-2026-12-17T23-22-20.jsonl").write_text(
            "\n".join(
                [
                    json.dumps(
                        {
                            "timestamp": "2026-12-17T23:21:00Z",
                            "type": "event_msg",
                            "payload": {
                                "type": "token_count",
                                "info": {"model_context_window": 258400},
                                "rate_limits": {
                                    "limit_id": "codex",
                                    "plan_type": "plus",
                                    "primary": {"used_percent": 28.0, "window_minutes": 300, "resets_at": past_reset},
                                    "secondary": {"used_percent": 98.0, "window_minutes": 10080, "resets_at": future_reset + 86400},
                                },
                            },
                        }
                    ),
                    json.dumps(
                        {
                            "timestamp": "2026-12-17T23:25:00Z",
                            "type": "event_msg",
                            "payload": {
                                "type": "token_count",
                                "info": {"model_context_window": 258400},
                                "rate_limits": {
                                    "limit_id": "premium",
                                    "plan_type": "plus",
                                    "primary": None,
                                    "secondary": None,
                                },
                            },
                        }
                    ),
                ]
            )
            + "\n",
            encoding="utf-8",
        )

        usage = self.service.get_usage_dashboard(refresh=True)

        # Codex math: 1000 input (800 cached, 200 uncached) + 150 output = 1150 total
        codex_tot = usage["runners"]["codex"]["totals"]
        self.assertEqual(codex_tot["input_tokens"], 1000)
        self.assertEqual(codex_tot["uncached_input_tokens"], 200)
        self.assertEqual(codex_tot["cached_tokens"], 800)
        self.assertEqual(codex_tot["output_tokens"], 150)
        self.assertEqual(codex_tot["total_tokens"], 1150)

        # Claude math: (10 + 500 + 100) = 610 input + 40 output = 650 total
        claude_tot = usage["runners"]["claude"]["totals"]
        self.assertEqual(claude_tot["input_tokens"], 610)
        self.assertEqual(claude_tot["uncached_input_tokens"], 10)
        self.assertEqual(claude_tot["cached_tokens"], 500)
        self.assertEqual(claude_tot["cache_write_tokens"], 100)
        self.assertEqual(claude_tot["output_tokens"], 40)
        self.assertEqual(claude_tot["total_tokens"], 650)
        self.assertAlmostEqual(claude_tot["cost_usd"], 0.25)

        # Combined totals
        self.assertEqual(usage["totals"]["total_tokens"], 1800)

        # Codex skipped null premium event and read expired 5h + active 7d windows
        c_wins = {w["key"]: w for w in usage["runners"]["codex"]["windows"]}
        self.assertTrue(c_wins["five_hour"]["is_expired"])
        self.assertEqual(c_wins["five_hour"]["used_percent"], 28.0)
        self.assertFalse(c_wins["seven_day"]["is_expired"])
        self.assertEqual(c_wins["seven_day"]["used_percent"], 98.0)

        # Claude unifiedWindows converted 0.12 -> 12.0%
        cl_wins = {w["key"]: w for w in usage["runners"]["claude"]["windows"]}
        self.assertEqual(cl_wins["five_hour"]["used_percent"], 12.0)
        self.assertEqual(cl_wins["five_hour"]["remaining_percent"], 88.0)
        self.assertFalse(cl_wins["five_hour"]["is_expired"])

        self.assertEqual(len(usage["rate_limit_history"]), 1)
        self.assertGreaterEqual(len(usage["recent_runs"]), 2)

    def test_claude_snapshot_additional_windows_telemetry_and_completed_preview(self):
        run_dir = self._write_task("preview-task", "# Задача с длинной историей\n", status="WAITING_FOR_APPROVAL")
        future_reset = int((datetime.now(timezone.utc) + timedelta(hours=4)).timestamp())
        iter1 = run_dir / "iteration-001"
        iter1.mkdir()
        (iter1 / "result.json").write_text(
            json.dumps(
                {
                    "status": "CONTINUE",
                    "summary": "Первый шаг",
                    "completed": ["Пункт 1", "Пункт 2", "Пункт 3", "Пункт 4"],
                    "remaining": ["Осталось 1"],
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )
        iter2 = run_dir / "iteration-002"
        iter2.mkdir()
        (iter2 / "runner.json").write_text(json.dumps({"runner": "claude"}), encoding="utf-8")
        (iter2 / "result.json").write_text(
            json.dumps(
                {
                    "status": "WAITING_FOR_APPROVAL",
                    "summary": "Второй шаг",
                    "completed": ["Свежий пункт 5"],
                    "remaining": ["Осталось 1"],
                },
                ensure_ascii=False,
            ),
            encoding="utf-8",
        )
        (iter2 / "events.jsonl").write_text(
            "\n".join(
                [
                    json.dumps(
                        {
                            "type": "rate_limit_event",
                            "written_at": "2026-12-18T10:00:00+00:00",
                            "rate_limit_info": {
                                "status": "allowed",
                                "unifiedWindows": {
                                    "five_hour": {"utilization": 0.05, "resetsAt": future_reset, "status": "allowed"},
                                },
                            },
                        }
                    ),
                    json.dumps(
                        {
                            "type": "result",
                            "subtype": "success",
                            "is_error": False,
                            "duration_api_ms": 3100,
                            "ttft_ms": 420,
                            "fast_mode_state": "off",
                            "fast_mode_disabled_reason": "sdk_opt_in_required",
                            "usage": {
                                "input_tokens": 20,
                                "cache_read_input_tokens": 200,
                                "cache_creation_input_tokens": 50,
                                "cache_creation": {"ephemeral_5m_input_tokens": 10, "ephemeral_1h_input_tokens": 40},
                                "output_tokens": 60,
                                "service_tier": "standard",
                                "speed": "standard",
                                "inference_geo": "global",
                            },
                            "modelUsage": {
                                "claude-opus-5-5": {
                                    "inputTokens": 20,
                                    "cacheReadInputTokens": 200,
                                    "cacheCreationInputTokens": 50,
                                    "outputTokens": 60,
                                    "thinkingTokens": 15,
                                    "costUSD": 0.12,
                                    "contextWindow": 1000000,
                                    "maxOutputTokens": 128000,
                                    "canonicalModel": "claude-opus-5-5",
                                    "provider": "firstParty",
                                    "costBasis": "list",
                                }
                            },
                        }
                    ),
                ]
            )
            + "\n",
            encoding="utf-8",
        )

        # Write a newer claude_quota_snapshot.json that supersedes iteration-002's rate_limit_event
        snapshot_path = self.fixture.root / "runs" / "claude_quota_snapshot.json"
        snapshot_path.write_text(
            json.dumps(
                {
                    "written_at": datetime.now(timezone.utc).isoformat(),
                    "credential_expires_at": "2027-02-01T00:00:00Z",
                    "info": {
                        "status": "allowed",
                        "overageStatus": "rejected",
                        "overageDisabledReason": "org_level_disabled",
                        "isUsingOverage": False,
                        "unifiedWindows": {
                            "five_hour": {"utilization": 0.25, "resetsAt": future_reset, "status": "allowed"},
                            "seven_day": {"utilization": 0.10, "resetsAt": future_reset + 86400, "status": "allowed"},
                            "seven_day_opus": {"utilization": 0.15, "resetsAt": future_reset + 86400, "status": "allowed"},
                        },
                        "usageScopes": {
                            "others": {
                                "seven_day_cowork": {"utilization": 0.02, "resetsAt": future_reset + 86400, "status": "allowed"},
                            }
                        },
                    },
                    "telemetry": {
                        "service_tier": "standard",
                        "speed": "standard",
                        "inference_geo": "global",
                        "fast_mode_state": "off",
                        "ttft_ms": 210,
                    },
                }
            ),
            encoding="utf-8",
        )

        tasks = {t["id"]: t for t in self.service.list_tasks()["tasks"]}
        self.assertEqual(
            tasks["preview-task"]["latest_completed"],
            ["Свежий пункт 5", "Пункт 1", "Пункт 2", "Пункт 3"],
        )

        detail = self.service.get_task_detail("preview-task")
        self.assertEqual(
            detail["overview"]["completed_preview"],
            ["Свежий пункт 5", "Пункт 1", "Пункт 2", "Пункт 3"],
        )

        usage = self.service.get_usage_dashboard(refresh=True)
        cl = usage["runners"]["claude"]
        wins = {w["key"]: w for w in cl["windows"]}
        self.assertEqual(wins["five_hour"]["used_percent"], 25.0)
        self.assertEqual(wins["seven_day"]["used_percent"], 10.0)
        self.assertEqual(wins["seven_day_opus"]["used_percent"], 15.0)
        self.assertEqual(wins["seven_day_cowork"]["used_percent"], 2.0)

        self.assertEqual(cl["credential_expires_at"], "2027-02-01T00:00:00Z")
        self.assertEqual(cl["telemetry"]["service_tier"], "standard")
        self.assertEqual(cl["telemetry"]["ttft_ms"], 210)
        self.assertEqual(cl["telemetry"]["max_output_tokens"], 128000)
        self.assertEqual(cl["models"][0]["reasoning_tokens"], 15)
        self.assertEqual(cl["models"][0]["max_output_tokens"], 128000)


if __name__ == "__main__":
    unittest.main()
