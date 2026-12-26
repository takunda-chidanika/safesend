package com.safesend.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.wallet.WalletTest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ApiDocumentationTest extends WalletTest {

    @Test
    void describesEveryCallItsHeadersAndItsErrors() {
        JsonNode paths = json(get("/v3/api-docs")).get("paths");
        assertThat(paths.propertyNames())
                .containsExactlyInAnyOrder("/api/transfers", "/api/transfers/{id}", "/api/accounts/{id}");

        JsonNode pay = paths.at("/~1api~1transfers/post");
        assertThat(pay.get("parameters").findValuesAsString("name")).contains("Idempotency-Key", "API-Version");
        assertThat(pay.get("responses").propertyNames())
                .containsExactlyInAnyOrder("202", "400", "404", "409", "422", "500");
        assertThat(paths.at("/~1api~1accounts~1{id}/get/responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "404", "500");
    }

    @Test
    void showsSwaggerUi() {
        var page = get("/swagger-ui/index.html");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("swagger-ui");
    }
}
