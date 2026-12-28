from collections.abc import Mapping
from dataclasses import dataclass, field
from typing import Self
from urllib.parse import urlsplit

from app.enums.mode import Mode


class SettingsError(Exception):
    """A setting is missing or wrong. The text names the setting, never its value."""


@dataclass(frozen=True)
class Settings:
    fraud_mode: Mode
    db_host: str
    db_port: int
    db_name: str
    db_user: str
    db_password: str = field(repr=False)
    kafka_bootstrap_servers: str
    # The name inside every token. It is only compared, because this service cannot reach the browser's address.
    jwt_issuer: str
    # Where Keycloak's public keys are fetched.
    jwt_keys_url: str
    # The key of the AI provider. None means that the AI is off, and that is the normal case.
    openai_api_key: str | None = field(default=None, repr=False)
    # Fixed names. They are fields only so that each test can use its own.
    requested_topic: str = "transfer.requested"
    scored_topic: str = "transfer.scored"
    dead_letter_topic: str = "fraud.dead-letter"
    consumer_group: str = "fraud-service"

    @classmethod
    def from_environment(cls, environment: Mapping[str, str]) -> Self:
        return cls(
            fraud_mode=_mode(_required(environment, "FRAUD_MODE")),
            db_host=_required(environment, "DB_HOST"),
            db_port=_port(environment.get("DB_PORT", "5432")),
            db_name=_required(environment, "DB_NAME"),
            db_user=_required(environment, "DB_USER"),
            db_password=_required(environment, "DB_PASSWORD"),
            kafka_bootstrap_servers=_required(environment, "KAFKA_BOOTSTRAP_SERVERS"),
            jwt_issuer=_required(environment, "JWT_ISSUER"),
            jwt_keys_url=_web_address(_required(environment, "JWT_KEYS_URL")),
            openai_api_key=environment.get("OPENAI_API_KEY", "").strip() or None,
        )


def _required(environment: Mapping[str, str], name: str) -> str:
    value = environment.get(name)
    if not value or value.isspace():
        raise SettingsError(f"{name} is required")
    return value


def _mode(text: str) -> Mode:
    try:
        return Mode(text)
    except ValueError:
        # No default: starting in the wrong mode would let the wrong rules decide.
        raise SettingsError(f"FRAUD_MODE must be one of {', '.join(Mode)}") from None


def _port(text: str) -> int:
    if not text.isdecimal() or not 1 <= int(text) <= 65535:
        raise SettingsError("DB_PORT must be a port number")
    return int(text)


def _web_address(text: str) -> str:
    try:
        address = urlsplit(text)
        is_valid = address.scheme in ("http", "https") and bool(address.hostname)
    except ValueError:
        is_valid = False
    if not is_valid:
        raise SettingsError("JWT_KEYS_URL must be a web address")
    return text
