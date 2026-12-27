import pytest

from app.config.settings import Settings, SettingsError
from app.enums.mode import Mode

GOOD = {
    "FRAUD_MODE": "LEGACY",
    "DB_HOST": "postgres",
    "DB_NAME": "fraud_db",
    "DB_USER": "fraud_user",
    "DB_PASSWORD": "dummy-password",
    "KAFKA_BOOTSTRAP_SERVERS": "kafka:9092",
}


def test_reads_the_environment():
    settings = Settings.from_environment(GOOD)

    assert (settings.db_host, settings.db_port, settings.kafka_bootstrap_servers) == ("postgres", 5432, "kafka:9092")
    # Agreed with the Compose file and contracts/.
    assert settings.requested_topic == "transfer.requested"
    assert settings.scored_topic == "transfer.scored"
    assert settings.consumer_group == "fraud-service"


@pytest.mark.parametrize("mode", ["LEGACY", "SHADOW", "LIVE"])
def test_reads_the_mode(mode: str):
    assert Settings.from_environment({**GOOD, "FRAUD_MODE": mode}).fraud_mode is Mode[mode]


@pytest.mark.parametrize("mode", ["legacy", "live", "LEGACY ", "OTHER", ""])
def test_refuses_an_unknown_mode(mode: str):
    with pytest.raises(SettingsError, match="FRAUD_MODE"):
        Settings.from_environment({**GOOD, "FRAUD_MODE": mode})


@pytest.mark.parametrize("name", GOOD)
def test_every_setting_is_required(name: str):
    environment = {key: value for key, value in GOOD.items() if key != name}
    with pytest.raises(SettingsError, match=name):
        Settings.from_environment(environment)


@pytest.mark.parametrize("port", ["abc", "0", "65536", ""])
def test_refuses_a_wrong_port(port: str):
    with pytest.raises(SettingsError, match="DB_PORT"):
        Settings.from_environment({**GOOD, "DB_PORT": port})


def test_never_shows_the_password():
    assert "dummy-password" not in repr(Settings.from_environment(GOOD))
