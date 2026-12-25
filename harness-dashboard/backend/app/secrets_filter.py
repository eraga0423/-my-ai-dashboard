from __future__ import annotations

import re

_SECRET_PATTERNS: tuple[tuple[re.Pattern[str], str], ...] = (
    # Private keys
    (
        re.compile(
            r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"
        ),
        "[REDACTED_PRIVATE_KEY]",
    ),
    # Database / URL credentials: scheme://user:pass@host
    (
        re.compile(r"([a-zA-Z][a-zA-Z0-9+.-]*://[^:\s/@]+:)([^@\s]+)(@)"),
        r"\1[REDACTED]\3",
    ),
    # Authorization / Bearer headers
    (
        re.compile(r"(?i)(Authorization\s*[:=]\s*Bearer\s+)([^\s\"']+)"),
        r"\1[REDACTED]",
    ),
    (
        re.compile(r"(?i)(Bearer\s+)([A-Za-z0-9._\-]{16,})"),
        r"\1[REDACTED]",
    ),
    # Key=Value or Key: Value style secrets
    (
        re.compile(
            r"(?i)(\b(?:password|passwd|pwd|secret|secret_key|api_key|apikey|access_token|refresh_token|private_key|client_secret|dsn|pgpassword|aws_secret_access_key|voxspire_token|openai_api_key|anthropic_api_key|claude_code_oauth_token)\b\s*[:=]\s*['\"]?)([^\s'\",;}{]+)"
        ),
        r"\1[REDACTED]",
    ),
    # OpenAI / Anthropic / GitHub / Stripe style tokens
    (
        re.compile(r"\b(sk-[A-Za-z0-9_-]{20,}|ghp_[A-Za-z0-9]{20,}|gho_[A-Za-z0-9]{20,})\b"),
        "[REDACTED_TOKEN]",
    ),
)


def redact_secrets(text: str) -> str:
    """Mask common credentials, tokens, DSNs, and private keys in output text."""
    if not text:
        return text
    result = text
    for pattern, replacement in _SECRET_PATTERNS:
        result = pattern.sub(replacement, result)
    return result
