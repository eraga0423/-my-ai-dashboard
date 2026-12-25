from __future__ import annotations

import base64
import getpass
import hashlib
import hmac
import json
import secrets
import sys
import time
from typing import Any

from fastapi import Depends, HTTPException, Request, status

from .config import Settings

PBKDF2_ITERATIONS = 260_000


def hash_password(password: str, salt: bytes | None = None) -> str:
    if salt is None:
        salt = secrets.token_bytes(16)
    dk = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt,
        PBKDF2_ITERATIONS,
    )
    return f"pbkdf2_sha256${PBKDF2_ITERATIONS}${salt.hex()}${dk.hex()}"


def verify_password(password: str, stored_hash: str) -> bool:
    if not stored_hash:
        return False
    parts = stored_hash.split("$")
    if len(parts) != 4 or parts[0] != "pbkdf2_sha256":
        return False
    try:
        iterations = int(parts[1])
        salt = bytes.fromhex(parts[2])
        expected = bytes.fromhex(parts[3])
    except ValueError:
        return False
    actual = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt,
        iterations,
    )
    return hmac.compare_digest(actual, expected)


def _b64url_encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(data: str) -> bytes:
    padding = "=" * (-len(data) % 4)
    return base64.urlsafe_b64decode(data + padding)


def create_access_token(username: str, settings: Settings) -> tuple[str, int]:
    if not settings.secret_key:
        raise RuntimeError("DASHBOARD_SECRET_KEY is not configured")
    now = int(time.time())
    exp = now + settings.token_ttl_seconds
    payload = json.dumps(
        {"sub": username, "iat": now, "exp": exp},
        separators=(",", ":"),
    ).encode("utf-8")
    payload_b64 = _b64url_encode(payload)
    sig = hmac.new(
        settings.secret_key.encode("utf-8"),
        payload_b64.encode("ascii"),
        hashlib.sha256,
    ).digest()
    return f"{payload_b64}.{_b64url_encode(sig)}", settings.token_ttl_seconds


def verify_access_token(token: str, settings: Settings) -> dict[str, Any] | None:
    if not token or not settings.secret_key:
        return None
    if settings.api_token and hmac.compare_digest(token, settings.api_token):
        return {"sub": settings.username, "auth_type": "api_token"}

    parts = token.split(".")
    if len(parts) != 2:
        return None
    payload_b64, sig_b64 = parts
    expected_sig = hmac.new(
        settings.secret_key.encode("utf-8"),
        payload_b64.encode("ascii"),
        hashlib.sha256,
    ).digest()
    try:
        actual_sig = _b64url_decode(sig_b64)
    except Exception:
        return None
    if not hmac.compare_digest(actual_sig, expected_sig):
        return None
    try:
        payload = json.loads(_b64url_decode(payload_b64).decode("utf-8"))
    except Exception:
        return None
    if int(payload.get("exp", 0)) < int(time.time()):
        return None
    return payload


def extract_token_from_request(request: Request, settings: Settings) -> str | None:
    auth_header = request.headers.get("Authorization", "")
    if auth_header.lower().startswith("bearer "):
        return auth_header[7:].strip()
    cookie_token = request.cookies.get(settings.cookie_name)
    if cookie_token:
        return cookie_token
    return None


def get_settings_from_app(request: Request) -> Settings:
    return request.app.state.settings


def require_auth(
    request: Request,
    settings: Settings = Depends(get_settings_from_app),
) -> dict[str, Any]:
    token = extract_token_from_request(request, settings)
    payload = verify_access_token(token, settings) if token else None
    if payload is None:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Authentication required",
            headers={"WWW-Authenticate": "Bearer"},
        )
    return payload


if __name__ == "__main__":
    if len(sys.argv) >= 2 and sys.argv[1] == "hash-password":
        pw = getpass.getpass("Password: ")
        print(hash_password(pw))
    else:
        print("Usage: python -m app.auth hash-password")
