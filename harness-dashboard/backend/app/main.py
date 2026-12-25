from __future__ import annotations

import asyncio
import hmac
import json
from collections import deque
from pathlib import Path
from typing import Any

from fastapi import Depends, FastAPI, HTTPException, Query, Request, Response, status
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from .auth import create_access_token, require_auth, verify_password
from .config import Settings, load_settings
from .harness_service import HarnessError, HarnessService
from .secrets_filter import redact_secrets


class LoginRequest(BaseModel):
    username: str
    password: str


class AnswerRequest(BaseModel):
    question_id: str
    answer: str


class StopRequest(BaseModel):
    confirm: bool = False


class ResolveApprovalRequest(BaseModel):
    note: str
    expected_iteration: int | None = None


class ResumePausedRequest(BaseModel):
    note: str | None = None
    expected_iteration: int | None = None


class CreateTaskRequest(BaseModel):
    task_id: str
    task_markdown: str
    workspace_mode: str = "clone_from"
    source_workspace: str | None = None
    runner: str | None = None
    model: str | None = None
    effort: str | None = None


class SetDefaultRunnerRequest(BaseModel):
    runner: str
    model: str | None = None
    effort: str | None = None


class SetTaskRunnerRequest(BaseModel):
    runner: str | None = None
    model: str | None = None
    effort: str | None = None


def create_app(settings: Settings | None = None) -> FastAPI:
    cfg = settings or load_settings()
    app = FastAPI(
        title="Voxspire AI Harness API",
        version="1.0.0",
        docs_url="/api/v1/docs",
        openapi_url="/api/v1/openapi.json",
    )
    app.state.settings = cfg
    service = HarnessService(cfg)
    app.state.service = service

    if cfg.cors_origins:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=list(cfg.cors_origins),
            allow_credentials=True,
            allow_methods=["*"],
            allow_headers=["*"],
        )

    @app.exception_handler(HarnessError)
    async def harness_error_handler(_: Request, exc: HarnessError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content={"detail": exc.message},
        )

    @app.get("/api/v1/health")
    async def health() -> dict[str, Any]:
        return {"status": "ok"}

    @app.post("/api/v1/auth/login")
    async def login(body: LoginRequest, response: Response) -> dict[str, Any]:
        user_ok = hmac.compare_digest(body.username, cfg.username)
        pass_ok = verify_password(body.password, cfg.password_hash)
        if not (user_ok and pass_ok):
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Invalid credentials",
            )
        token, ttl = create_access_token(cfg.username, cfg)
        response.set_cookie(
            key=cfg.cookie_name,
            value=token,
            max_age=ttl,
            httponly=True,
            secure=cfg.cookie_secure,
            samesite="lax",
            path="/",
        )
        return {
            "access_token": token,
            "token_type": "bearer",
            "expires_in": ttl,
            "username": cfg.username,
        }

    @app.post("/api/v1/auth/logout")
    async def logout(response: Response) -> dict[str, Any]:
        response.delete_cookie(key=cfg.cookie_name, path="/")
        return {"ok": True}

    @app.get("/api/v1/auth/me")
    async def me(user: dict[str, Any] = Depends(require_auth)) -> dict[str, Any]:
        return {"username": user.get("sub", cfg.username)}

    @app.get("/api/v1/runners")
    async def get_runners(_: dict[str, Any] = Depends(require_auth)) -> dict[str, Any]:
        return service.get_runners_status()

    @app.get("/api/v1/usage")
    async def get_usage(
        refresh: bool = Query(default=False),
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.get_usage_dashboard(refresh=refresh)

    @app.post("/api/v1/usage/probe-claude")
    async def probe_claude_usage(
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.probe_claude_quota()

    @app.put("/api/v1/runners/default")
    async def set_default_runner(
        body: SetDefaultRunnerRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.set_default_runner(body.runner, body.model, body.effort)

    @app.put("/api/v1/tasks/{task_id}/runner")
    async def set_task_runner(
        task_id: str,
        body: SetTaskRunnerRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.set_task_runner(task_id, body.runner, body.model, body.effort)

    @app.get("/api/v1/tasks")
    async def list_tasks(_: dict[str, Any] = Depends(require_auth)) -> dict[str, Any]:
        return service.list_tasks()

    @app.get("/api/v1/workspaces")
    async def list_workspaces(_: dict[str, Any] = Depends(require_auth)) -> dict[str, Any]:
        return {"workspaces": service.list_workspaces()}

    @app.post("/api/v1/tasks")
    async def create_task(
        body: CreateTaskRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.create_task(
            task_id=body.task_id,
            task_markdown=body.task_markdown,
            workspace_mode=body.workspace_mode,
            source_workspace=body.source_workspace,
            runner=body.runner,
            model=body.model,
            effort=body.effort,
        )

    @app.get("/api/v1/tasks/{task_id}")
    async def task_detail(
        task_id: str, _: dict[str, Any] = Depends(require_auth)
    ) -> dict[str, Any]:
        return service.get_task_detail(task_id)

    @app.get("/api/v1/tasks/{task_id}/reports")
    async def task_reports(
        task_id: str,
        path: str | None = Query(default=None),
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.list_and_read_reports(task_id, path)

    @app.get("/api/v1/tasks/{task_id}/reports/download")
    async def download_task_report(
        task_id: str,
        path: str | None = Query(default=None),
        _: dict[str, Any] = Depends(require_auth),
    ) -> Response:
        filename, content = service.read_report_for_download(task_id, path)
        safe_name = filename.replace('"', "").replace("\r", "").replace("\n", "")
        return Response(
            content=content.encode("utf-8"),
            media_type="text/markdown; charset=utf-8",
            headers={
                "Content-Disposition": f'attachment; filename="{safe_name}"',
            },
        )

    @app.get("/api/v1/tasks/{task_id}/git")
    async def task_git(
        task_id: str, _: dict[str, Any] = Depends(require_auth)
    ) -> dict[str, Any]:
        return service.get_git_info(task_id)

    @app.post("/api/v1/tasks/{task_id}/answer")
    async def submit_answer(
        task_id: str,
        body: AnswerRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.answer_question(task_id, body.question_id, body.answer)

    @app.post("/api/v1/tasks/{task_id}/actions/watch")
    async def action_watch(
        task_id: str, _: dict[str, Any] = Depends(require_auth)
    ) -> dict[str, Any]:
        return service.start_watch(task_id)

    @app.post("/api/v1/tasks/{task_id}/actions/stop")
    async def action_stop(
        task_id: str,
        body: StopRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.stop_process(task_id, body.confirm)

    @app.post("/api/v1/tasks/{task_id}/actions/resolve-approval")
    async def action_resolve_approval(
        task_id: str,
        body: ResolveApprovalRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.resolve_approval(task_id, body.note, body.expected_iteration)

    @app.post("/api/v1/tasks/{task_id}/actions/resume-paused")
    async def action_resume_paused(
        task_id: str,
        body: ResumePausedRequest,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.resume_paused(task_id, body.note, body.expected_iteration)

    @app.post("/api/v1/tasks/{task_id}/actions/publish-mr")
    async def action_publish_mr(
        task_id: str,
        _: dict[str, Any] = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.publish_mr(task_id)

    @app.post("/api/v1/actions/tick")
    async def action_tick(_: dict[str, Any] = Depends(require_auth)) -> dict[str, Any]:
        return service.trigger_tick()

    @app.get("/api/v1/tasks/{task_id}/events/stream")
    async def stream_events(
        task_id: str,
        request: Request,
        iteration: int | None = Query(default=None),
        tail: int = Query(default=80, ge=0, le=500),
        _: dict[str, Any] = Depends(require_auth),
    ) -> StreamingResponse:
        events_path, log_path = service.resolve_stream_files(task_id, iteration)

        async def event_generator():
            events_pos = 0
            log_pos = 0

            def _read_tail(path: Path | None, limit: int) -> tuple[list[str], int]:
                if not path or not path.exists():
                    return [], 0
                lines: deque[str] = deque(maxlen=limit)
                with path.open("r", encoding="utf-8", errors="replace") as f:
                    for line in f:
                        lines.append(line.rstrip("\n"))
                    pos = f.tell()
                return list(lines), pos

            init_events, events_pos = _read_tail(events_path, tail)
            init_logs, log_pos = _read_tail(log_path, min(tail, 40))

            for raw in init_events:
                payload = json.dumps(
                    {"source": "events", "line": redact_secrets(raw)},
                    ensure_ascii=False,
                )
                yield f"event: harness_event\ndata: {payload}\n\n"

            for raw in init_logs:
                payload = json.dumps(
                    {"source": "supervisor_log", "line": redact_secrets(raw)},
                    ensure_ascii=False,
                )
                yield f"event: supervisor_log\ndata: {payload}\n\n"

            keepalive_ticks = 0
            while True:
                if await request.is_disconnected():
                    break

                emitted = False
                if events_path and events_path.exists():
                    size = events_path.stat().st_size
                    if size < events_pos:
                        events_pos = 0
                    if size > events_pos:
                        with events_path.open("r", encoding="utf-8", errors="replace") as f:
                            f.seek(events_pos)
                            for line in f:
                                line = line.rstrip("\n")
                                if line:
                                    payload = json.dumps(
                                        {"source": "events", "line": redact_secrets(line)},
                                        ensure_ascii=False,
                                    )
                                    yield f"event: harness_event\ndata: {payload}\n\n"
                                    emitted = True
                            events_pos = f.tell()

                if log_path and log_path.exists():
                    size = log_path.stat().st_size
                    if size < log_pos:
                        log_pos = 0
                    if size > log_pos:
                        with log_path.open("r", encoding="utf-8", errors="replace") as f:
                            f.seek(log_pos)
                            for line in f:
                                line = line.rstrip("\n")
                                if line:
                                    payload = json.dumps(
                                        {"source": "supervisor_log", "line": redact_secrets(line)},
                                        ensure_ascii=False,
                                    )
                                    yield f"event: supervisor_log\ndata: {payload}\n\n"
                                    emitted = True
                            log_pos = f.tell()

                if emitted:
                    keepalive_ticks = 0
                else:
                    keepalive_ticks += 1
                    if keepalive_ticks >= 25:
                        yield ": keepalive\n\n"
                        keepalive_ticks = 0

                await asyncio.sleep(0.6)

        return StreamingResponse(
            event_generator(),
            media_type="text/event-stream",
            headers={
                "Cache-Control": "no-cache",
                "X-Accel-Buffering": "no",
            },
        )

    static_dir = cfg.static_dir
    if static_dir.exists():
        assets_dir = static_dir / "assets"
        if assets_dir.exists():
            app.mount("/assets", StaticFiles(directory=str(assets_dir)), name="assets")

        @app.get("/{full_path:path}")
        async def spa_fallback(full_path: str) -> Response:
            if full_path.startswith("api/"):
                raise HTTPException(status_code=404, detail="Not found")
            candidate = (static_dir / full_path).resolve()
            if full_path and candidate.is_file() and static_dir in candidate.parents:
                return FileResponse(str(candidate))
            index = static_dir / "index.html"
            if index.exists():
                return FileResponse(
                    str(index),
                    headers={"Cache-Control": "no-cache, no-store, must-revalidate"},
                )
            raise HTTPException(status_code=404, detail="Frontend not built")

    return app


app = create_app()
