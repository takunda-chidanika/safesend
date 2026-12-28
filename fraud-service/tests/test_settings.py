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
    "JWT_ISSUER": "http://localhost:8080/auth/realms/safesend",
    "JWT_KEYS_URL": "http://keycloak:8080/auth/realms/safesend/protocol/openid-connect/certs",
}


def test_reads_the_environment():
    settings = Settings.from_environment(GOOD)

    assert settings.jwt_issuer == GOOD["JWT_ISSUER"]
    assert settings.jwt_keys_url == GOOD["JWT_KEYS_URL"]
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


@pytest.mark.parametrize("name", ["JWT_ISSUER", "JWT_KEYS_URL"])
@pytest.mark.parametrize("value", ["", " "])
def test_refuses_an_empty_login_setting(name: str, value: str):
    with pytest.raises(SettingsError, match=name):
        Settings.from_environment({**GOOD, name: value})


@pytest.mark.parametrize("url", ["keycloak:8080/certs", "file:///etc/passwd", "http://", "http:///certs", "http://[x"])
def test_refuses_an_address_of_the_keys_that_is_no_web_address(url: str):
    with pytest.raises(SettingsError, match="JWT_KEYS_URL"):
        Settings.from_environment({**GOOD, "JWT_KEYS_URL": url})


def test_never_shows_the_password():
    assert "dummy-password" not in repr(Settings.from_environment(GOOD))


@pytest.mark.parametrize("key", [None, "", " "])
def test_without_a_key_the_ai_is_off(key: str | None):
    environment = GOOD if key is None else {**GOOD, "OPENAI_API_KEY": key}

    assert Settings.from_environment(environment).openai_api_key is None


def test_reads_the_key_of_the_ai_and_never_shows_it():
    settings = Settings.from_environment({**GOOD, "OPENAI_API_KEY": "dummy-key\n"})

    assert settings.openai_api_key == "dummy-key"
    assert "dummy-key" not in repr(settings)
