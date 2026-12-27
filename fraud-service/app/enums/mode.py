from enum import StrEnum


class Mode(StrEnum):
    """Which rules run, and which of them decide. See ADR 0008."""

    LEGACY = "LEGACY"
    SHADOW = "SHADOW"
    LIVE = "LIVE"
