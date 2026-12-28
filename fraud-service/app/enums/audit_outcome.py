from enum import StrEnum


class AuditOutcome(StrEnum):
    APPROVE = "APPROVE"
    REVIEW = "REVIEW"
    BLOCK = "BLOCK"
    REPUBLISHED = "REPUBLISHED"
    REFUSED = "REFUSED"
    WRITTEN = "WRITTEN"
