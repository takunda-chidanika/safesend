package com.safesend.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.wallet.WalletTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ApiDocumentationTest extends WalletTest {

    @Test
    void describesEveryCallItsHeadersAndItsErrors() {
        JsonNode paths = json(getWithoutToken("/v3/api-docs")).get("paths");
        assertThat(paths.propertyNames())
                .containsExactlyInAnyOrder("/api/transfers", "/api/transfers/{id}", "/api/accounts", "/api/accounts/{id}");

        JsonNode pay = paths.at("/~1api~1transfers/post");
        assertThat(pay.get("parameters").findValuesAsString("name")).contains("Idempotency-Key", "API-Version");
        assertThat(pay.get("responses").propertyNames())
                .containsExactlyInAnyOrder("202", "400", "401", "403", "404", "409", "422", "500", "503");
        assertThat(paths.at("/~1api~1accounts~1{id}/get/responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404", "500", "503");
        for (String list : List.of("/~1api~1transfers/get", "/~1api~1accounts/get")) {
            assertThat(paths.at(list + "/responses").propertyNames()).as(list)
                    .containsExactlyInAnyOrder("200", "400", "401", "403", "500", "503");
        }
    }

    @Test
    void saysThatEveryCallNeedsABearerTokenAndAsksForNoUserId() {
        JsonNode document = json(getWithoutToken("/v3/api-docs"));

        assertThat(document.at("/components/securitySchemes/token/type").asString()).isEqualTo("http");
        assertThat(document.at("/components/securitySchemes/token/scheme").asString()).isEqualTo("bearer");
        for (String call : List.of("/~1api~1transfers/post", "/~1api~1transfers~1{id}/get", "/~1api~1accounts~1{id}/get",
                "/~1api~1transfers/get", "/~1api~1accounts/get")) {
            JsonNode described = document.at("/paths" + call);
            assertThat(described.at("/security/0").propertyNames()).as(call).containsExactly("token");
            assertThat(described.get("parameters").findValuesAsString("name")).as(call)
                    .isSubsetOf("Idempotency-Key", "API-Version", "id");
        }
    }

    @Test
    void showsSwaggerUi() {
        var page = getWithoutToken("/swagger-ui/index.html");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("swagger-ui");
    }
}
