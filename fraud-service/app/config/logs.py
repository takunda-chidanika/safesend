import logging


def configure_logging() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    # At DEBUG aiokafka logs whole events, so its level does not follow ours.
    logging.getLogger("aiokafka").setLevel(logging.WARNING)
