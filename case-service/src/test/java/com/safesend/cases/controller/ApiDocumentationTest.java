package com.safesend.cases.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.CaseTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ApiDocumentationTest extends CaseTest {

    @Test
    void describesEveryCallItsParametersAndItsErrors() {
        JsonNode paths = json(getWithoutToken("/v3/api-docs")).get("paths");
        assertThat(paths.propertyNames()).containsExactlyInAnyOrder("/api/cases", "/api/cases/{id}",
                "/api/cases/{id}/resolve", "/api/set-aside-events", "/api/set-aside-events/{id}/replay");
        assertThat(paths.at("/~1api~1set-aside-events/get/responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "500", "503");
        assertThat(paths.at("/~1api~1set-aside-events~1{id}~1replay/post/responses").propertyNames())
                .containsExactlyInAnyOrder("202", "400", "401", "403", "404", "500", "503");
        assertThat(paths.at("/~1api~1cases~1{id}~1resolve/post/responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404", "409", "500", "503");

        JsonNode list = paths.at("/~1api~1cases/get");
        assertThat(list.get("parameters").findValuesAsString("name")).containsExactlyInAnyOrder("status", "API-Version");
        assertThat(list.get("responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "500", "503");
        assertThat(paths.at("/~1api~1cases~1{id}/get/responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404", "500", "503");
    }

    @Test
    void saysThatEveryCallNeedsABearerTokenAndAsksForNoUserId() {
        JsonNode document = json(getWithoutToken("/v3/api-docs"));

        assertThat(document.at("/components/securitySchemes/token/scheme").asString()).isEqualTo("bearer");
        for (String call : List.of("/~1api~1cases/get", "/~1api~1cases~1{id}/get",
                "/~1api~1cases~1{id}~1resolve/post", "/~1api~1set-aside-events/get",
                "/~1api~1set-aside-events~1{id}~1replay/post")) {
            JsonNode described = document.at("/paths" + call);
            assertThat(described.at("/security/0").propertyNames()).as(call).containsExactly("token");
            assertThat(described.get("parameters").findValuesAsString("name")).as(call)
                    .isSubsetOf("status", "API-Version", "id");
        }
    }

    @Test
    void showsSwaggerUi() {
        assertThat(getWithoutToken("/swagger-ui/index.html").body()).contains("swagger-ui");
    }
}
