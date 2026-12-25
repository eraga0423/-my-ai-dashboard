from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Settings:
    harness_root: Path
    workspace_root: Path
    static_dir: Path
    username: str
    password_hash: str
    secret_key: str
    cookie_name: str
    cookie_secure: bool
    token_ttl_seconds: int
    api_token: str | None
    cors_origins: tuple[str, ...]


def load_settings() -> Settings:
    harness_root = Path(
        os.environ.get("HARNESS_ROOT", "/home/ubuntu/geo_project/_harness")
    ).resolve()
    workspace_root = Path(
        os.environ.get("WORKSPACE_ROOT", "/var/lib/voxspire-agent/workspace")
    ).resolve()
    static_dir = Path(
        os.environ.get(
            "DASHBOARD_STATIC_DIR",
            "/opt/voxspire-harness-dashboard/frontend/dist",
        )
    ).resolve()

    cors_raw = os.environ.get("DASHBOARD_CORS_ORIGINS", "")
    cors_origins = tuple(
        origin.strip() for origin in cors_raw.split(",") if origin.strip()
    )

    return Settings(
        harness_root=harness_root,
        workspace_root=workspace_root,
        static_dir=static_dir,
        username=os.environ.get("DASHBOARD_USERNAME", "admin"),
        password_hash=os.environ.get("DASHBOARD_PASSWORD_HASH", ""),
        secret_key=os.environ.get("DASHBOARD_SECRET_KEY", ""),
        cookie_name=os.environ.get("DASHBOARD_COOKIE_NAME", "voxspire_session"),
        cookie_secure=os.environ.get("DASHBOARD_COOKIE_SECURE", "true").lower()
        in {"1", "true", "yes"},
        token_ttl_seconds=int(
            os.environ.get("DASHBOARD_TOKEN_TTL_SECONDS", str(60 * 60 * 24 * 7))
        ),
        api_token=os.environ.get("DASHBOARD_API_TOKEN") or None,
        cors_origins=cors_origins,
    )
