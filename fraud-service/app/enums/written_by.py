from enum import StrEnum


class WrittenBy(StrEnum):
    """Who wrote a summary. The screen labels the text of an AI."""

    RULES = "RULES"
    AI = "AI"
