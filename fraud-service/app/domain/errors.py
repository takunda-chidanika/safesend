class EventRefused(Exception):
    """An event that must not be processed. The text ends up in the log, so it never holds a value from the event."""
