from collections.abc import Mapping
from dataclasses import dataclass, field
from typing import Self


class SettingsError(Exception):
    """A setting is missing or wrong. The text names the setting, never its value."""


@dataclass(frozen=True)
class Settings:
    db_host: str
    db_port: int
    db_name: str
    db_user: str
    db_password: str = field(repr=False)
    kafka_bootstrap_servers: str
    # Fixed names. They are fields only so that each test can use its own.
    requested_topic: str = "transfer.requested"
    scored_topic: str = "transfer.scored"
    consumer_group: str = "fraud-service"

    @classmethod
    def from_environment(cls, environment: Mapping[str, str]) -> Self:
        # Starting in another mode would suggest that rules are running which do not exist yet.
        if _required(environment, "FRAUD_MODE") != "LEGACY":
            raise SettingsError("FRAUD_MODE must be LEGACY. The other modes do not exist yet")
        return cls(
            db_host=_required(environment, "DB_HOST"),
            db_port=_port(environment.get("DB_PORT", "5432")),
            db_name=_required(environment, "DB_NAME"),
            db_user=_required(environment, "DB_USER"),
            db_password=_required(environment, "DB_PASSWORD"),
            kafka_bootstrap_servers=_required(environment, "KAFKA_BOOTSTRAP_SERVERS"),
        )


def _required(environment: Mapping[str, str], name: str) -> str:
    value = environment.get(name)
    if not value:
        raise SettingsError(f"{name} is required")
    return value


def _port(text: str) -> int:
    if not text.isdecimal() or not 1 <= int(text) <= 65535:
        raise SettingsError("DB_PORT must be a port number")
    return int(text)
