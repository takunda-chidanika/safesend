from enum import StrEnum


class AuditOutcome(StrEnum):
    APPROVE = "APPROVE"
    REVIEW = "REVIEW"
    REPUBLISHED = "REPUBLISHED"
