package com.safesend.cases.client;

import com.safesend.cases.domain.NoSummary;
import com.safesend.cases.domain.Summary;
import com.safesend.cases.domain.SummaryReason;
import com.safesend.cases.enums.WrittenBy;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks fraud for the summary of a held payment. Fraud keeps one for each payment, so asking twice gives the same one.
 * The exceptions name the wrong field but never its value, and have no cause, because Jackson repeats the value.
 */
@Component
public class FraudSummaryClient {

    /** Far more than the longest answer that is allowed. */
    private static final int MOST_BYTES = 100_000;
    private static final Pattern UTC_TIME =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?Z");

    private final RestClient fraud;
    private final JsonMapper json;

    FraudSummaryClient(RestClient fraud, JsonMapper json) {
        this.fraud = fraud;
        this.json = json;
    }

    /** @throws NoSummary if there is none this time, for whatever reason */
    public Summary summaryOf(UUID transferId) {
        JsonNode answer = parse(ask(transferId));
        if (!text(answer, "transferId").equals(transferId.toString())) {
            throw wrong("transferId");
        }
        return Summary.receive(writtenBy(answer), text(answer, "whatHappened"),
                list(answer, "reasons").stream()
                        .map(reason -> new SummaryReason(text(reason, "code"), text(reason, "explanation"))).toList(),
                list(answer, "whatToCheck").stream().map(point -> asText("whatToCheck", point)).toList(),
                createdAt(answer));
    }

    private byte[] ask(UUID transferId) {
        try {
            return fraud.post().uri("/api/fraud/summaries").contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON).body(Map.of("transferId", transferId))
                    .exchange((request, response) -> body(response));
        } catch (RestClientException e) {
            throw new NoSummary("fraud did not answer, "
                    + NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName());
        }
    }

    private static byte[] body(ClientHttpResponse response) throws IOException {
        if (response.getStatusCode() != HttpStatus.OK) {
            throw new NoSummary("fraud answered " + response.getStatusCode().value());
        }
        byte[] body = response.getBody().readNBytes(MOST_BYTES + 1);
        if (body.length > MOST_BYTES) {
            throw new NoSummary("the answer is too long");
        }
        return body;
    }

    private JsonNode parse(byte[] body) {
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            throw new NoSummary("the answer is not valid JSON");
        }
    }

    private static WrittenBy writtenBy(JsonNode answer) {
        try {
            return WrittenBy.valueOf(text(answer, "writtenBy"));
        } catch (IllegalArgumentException e) {
            throw wrong("writtenBy");
        }
    }

    private static Instant createdAt(JsonNode answer) {
        String time = text(answer, "createdAt");
        if (!UTC_TIME.matcher(time).matches()) {
            throw wrong("createdAt");
        }
        try {
            return Instant.parse(time);
        } catch (DateTimeException e) {
            throw wrong("createdAt");
        }
    }

    private static List<JsonNode> list(JsonNode answer, String field) {
        if (!answer.path(field).isArray()) {
            throw wrong(field);
        }
        return answer.path(field).valueStream().toList();
    }

    private static String text(JsonNode parent, String field) {
        return asText(field, parent.path(field));
    }

    private static String asText(String field, JsonNode node) {
        if (!node.isString()) {
            throw wrong(field);
        }
        return node.stringValue();
    }

    private static NoSummary wrong(String field) {
        return new NoSummary("the answer has a missing or wrong " + field);
    }
}
