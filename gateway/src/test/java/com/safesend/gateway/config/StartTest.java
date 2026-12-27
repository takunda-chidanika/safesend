package com.safesend.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.gateway.GatewayTest;
import com.safesend.gateway.TestKeycloak;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A gateway that cannot do its work must not start, because NGINX would send it customers. */
class StartTest extends GatewayTest {

    private static final Map<String, String> SETTINGS = Map.of("WALLET_URL", "http://wallet:8080",
            "CASES_URL", "http://cases:8080", "FRAUD_URL", "http://fraud:8000", "INSTANCE_NAME", INSTANCE,
            ISSUER_PROPERTY, TestKeycloak.ISSUER, KEYS_PROPERTY, "http://127.0.0.1:1/certs");

    @Test
    void startsWithAllSettings() {
        assertThat(startWith(SETTINGS)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"WALLET_URL", "CASES_URL", "FRAUD_URL", "INSTANCE_NAME", ISSUER_PROPERTY, KEYS_PROPERTY})
    void doesNotStartWithoutASetting(String name) {
        var settings = new LinkedHashMap<>(SETTINGS);
        settings.remove(name);
        assertThatThrownBy(() -> startWith(settings)).hasStackTraceContaining(name.substring(name.lastIndexOf('.') + 1));

        settings.put(name, " ");
        assertThatThrownBy(() -> startWith(settings)).hasStackTraceContaining("is required");
    }

    @ParameterizedTest
    @ValueSource(strings = {"wallet:8080", "wallet", "http:///", "ftp://wallet:8080", "http://wallet:8080/api"})
    void doesNotStartWithAWrongAddressOfAService(String address) {
        for (String name : List.of("WALLET_URL", "CASES_URL", "FRAUD_URL")) {
            var settings = new LinkedHashMap<>(SETTINGS);
            settings.put(name, address);
            assertThatThrownBy(() -> startWith(settings)).hasStackTraceContaining(name + " must look like");
        }
    }

    private static boolean startWith(Map<String, String> settings) {
        try (var gateway = start(settings.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new))) {
            return gateway.isRunning();
        }
    }
}
