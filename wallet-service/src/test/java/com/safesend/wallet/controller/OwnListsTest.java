package com.safesend.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.wallet.WalletTest;
import com.safesend.wallet.domain.FraudDecision;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.dto.ListedTransferResponse;
import com.safesend.wallet.dto.TransferListResponse;
import com.safesend.wallet.enums.Decision;
import com.safesend.wallet.service.SettlementService;
import com.safesend.wallet.service.TransferService;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** The accounts and the recent payments of the customer who is logged in. */
class OwnListsTest extends WalletTest {

    private static final String ACCOUNTS = "/api/accounts";
    private static final String TRANSFERS = "/api/transfers";
    private static final Instant NOON = Instant.parse("2026-01-15T12:00:00Z");

    @Autowired
    private SettlementService settlements;

    @Autowired
    private TransferService transfers;

    @Autowired
    private TransactionTemplate transaction;

    private TestAccount mine;
    private TestAccount mySecond;
    private TestAccount other;
    private TestAccount stranger;

    @BeforeEach
    void openAccounts() {
        mine = openAccount("1000.00");
        mySecond = openAccount("500.00");
        other = openAccount(UUID.randomUUID(), "1000.00");
        stranger = openAccount(UUID.randomUUID(), "1000.00");
    }

    @Test
    void listsEveryOwnAccountInOrderOfItsNumberAndNoOther() {
        pending(mine, other, "100.00");

        JsonNode answer = ok(get(ACCOUNTS));

        assertThat(answer.propertyNames()).containsExactly("accounts");
        assertThat(ids(answer.get("accounts"))).containsExactlyElementsOf(Stream.of(mine, mySecond)
                .sorted(Comparator.comparing(TestAccount::number)).map(TestAccount::id).toList());
        for (JsonNode account : answer.get("accounts")) {
            assertThat(account).isEqualTo(json(get(ACCOUNTS + "/" + account.get("id").asString())));
        }
    }

    @Test
    void masksEveryAccountNumber() {
        insert(mine, other, "PENDING", NOON);
        insert(other, mySecond, "COMPLETED", NOON.plusSeconds(1));

        HttpResponse<String> accounts = get(ACCOUNTS);
        HttpResponse<String> transfers = get(TRANSFERS);

        assertThat(json(accounts).get("accounts").findValuesAsString("accountNumber"))
                .containsExactlyInAnyOrder(masked(mine), masked(mySecond));
        assertThat(json(transfers).get("transfers").findValuesAsString("otherAccountNumber"))
                .containsExactly(masked(other), masked(other));
        assertThat(accounts.body() + transfers.body())
                .doesNotContain(mine.number(), mySecond.number(), other.number());
    }

    @Test
    void showsAPaymentToItsSenderAtOnceAndWithEveryDetail() {
        UUID id = pending(mine, other, "100.00");
        JsonNode single = json(get(TRANSFERS + "/" + id));

        JsonNode answer = ok(get(TRANSFERS));

        assertThat(answer.propertyNames()).containsExactlyInAnyOrder("transfers", "hasMore");
        assertThat(answer.get("hasMore").isBoolean()).isTrue();
        JsonNode sent = answer.at("/transfers/0");
        assertThat(sent.propertyNames()).containsExactlyInAnyOrder(
                "id", "direction", "accountId", "otherAccountNumber", "amount", "currency", "status", "occurredAt");
        assertThat(sent.get("id").asString()).isEqualTo(id.toString());
        assertThat(sent.get("direction").asString()).isEqualTo("SENT");
        assertThat(sent.get("accountId").asString()).isEqualTo(mine.id().toString());
        assertThat(sent.get("amount").isString()).isTrue();
        assertThat(sent.get("amount").asString()).isEqualTo("100.00");
        assertThat(sent.get("currency").asString()).isEqualTo("USD");
        assertThat(sent.get("status").asString()).isEqualTo("PENDING");
        assertThat(sent.get("occurredAt")).isEqualTo(single.get("createdAt"));
    }

    @Test
    void theSenderSeesEveryStatus() {
        insert(mine, other, "PENDING", NOON.plusSeconds(3));
        insert(mine, other, "IN_REVIEW", NOON.plusSeconds(2));
        insert(mine, other, "COMPLETED", NOON.plusSeconds(1));
        insert(mine, other, "REJECTED", NOON);

        assertThat(ok(get(TRANSFERS)).get("transfers").findValuesAsString("status"))
                .containsExactly("PENDING", "IN_REVIEW", "COMPLETED", "REJECTED");
    }

    /** Otherwise the recipient would learn that a payment is being checked, or was refused. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW", "REJECTED"})
    void theRecipientSeesAPaymentOnlyOnceItIsCompleted(String hidden) {
        UUID id = insert(other, mine, hidden, NOON);
        assertThat(get(TRANSFERS).body()).isEqualTo("{\"transfers\":[],\"hasMore\":false}");

        complete(id, mine, NOON.plusSeconds(60));

        JsonNode received = ok(get(TRANSFERS)).get("transfers");
        assertThat(ids(received)).containsExactly(id);
        assertThat(received.at("/0/direction").asString()).isEqualTo("RECEIVED");
        assertThat(received.at("/0/accountId").asString()).isEqualTo(mine.id().toString());
        assertThat(received.at("/0/otherAccountNumber").asString()).isEqualTo(masked(other));
        assertThat(received.at("/0/status").asString()).isEqualTo("COMPLETED");
    }

    /** Otherwise the recipient could tell from the time that the payment was held. */
    @Test
    void aPaymentThatWasHeldIsListedFirstAndAtTheTimeItArrived() {
        UUID held = insert(other, mine, "IN_REVIEW", NOON.minusSeconds(3600));
        List<UUID> others = insertMany(stranger, mine, 20);

        complete(held, mine, NOON.plusSeconds(100));

        JsonNode answer = ok(get(TRANSFERS));
        assertList(answer, Stream.concat(Stream.of(held), others.reversed().stream()).limit(20).toList(), true);
        assertThat(answer.at("/transfers/0/occurredAt").asString()).isEqualTo("2026-01-15T12:01:40Z");
    }

    @Test
    void noAnswerToTheRecipientHoldsTheTimeOfTheRequest() {
        UUID first = pending(other, mine, "10.00");
        UUID second = pending(other, mine, "10.00");
        approve(second);
        approve(first);

        HttpResponse<String> list = get(TRANSFERS);

        assertList(ok(list), List.of(first, second), false);
        assertThat(ok(list).at("/transfers/0/occurredAt").asString()).isEqualTo(time("""
                SELECT created_at FROM ledger_entries WHERE direction = 'CREDIT' AND transfer_id = ?""", first));
        for (UUID id : List.of(first, second)) {
            HttpResponse<String> single = get(TRANSFERS + "/" + id);
            assertThat(single.statusCode()).isEqualTo(404);
            assertThat(list.body() + get(ACCOUNTS).body() + single.body())
                    .doesNotContain(time("SELECT created_at FROM transfers WHERE id = ?", id));
        }
    }

    /** The wallet never writes such an entry. If a mistake ever did, it must not reveal the payment. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW", "REJECTED"})
    void aCreditOfAnUnfinishedPaymentStaysHidden(String hidden) {
        List<UUID> visible = insertMany(other, mine, 20);
        credit(insert(other, mine, hidden, NOON), mine, NOON.plusSeconds(500));

        assertList(ok(get(TRANSFERS)), visible.reversed(), false);
    }

    /** Hidden payments are newer than the visible ones here, so they would also push those out of the list. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW", "REJECTED"})
    void hasMoreAndTheLimitDoNotRevealHiddenPayments(String hidden) {
        List<UUID> visible = insertMany(other, mine, 20);
        IntStream.range(0, 25).forEach(i -> insert(other, mine, hidden, NOON.plusSeconds(1000 + i)));

        assertList(ok(get(TRANSFERS)), visible.reversed(), false);
    }

    @Test
    void listsAtMostTheNewest20AndSaysWhetherThereAreMore() {
        List<UUID> oldestFirst = new ArrayList<>(insertMany(mine, other, 20));
        assertList(ok(get(TRANSFERS)), oldestFirst.reversed(), false);

        oldestFirst.add(insert(mine, other, "PENDING", NOON.plusSeconds(500)));

        assertList(ok(get(TRANSFERS)), oldestFirst.reversed().subList(0, 20), true);
    }

    /** The database returns rows in the order they were added if nobody asks for another one, so that is the oldest first. */
    @Test
    void picksTheNewestOfManySentPayments() {
        List<UUID> oldestFirst = insertMany(mine, other, 30);

        assertList(ok(get(TRANSFERS)), oldestFirst.reversed().subList(0, 20), true);
    }

    @Test
    void picksTheNewestOfManyReceivedPayments() {
        List<UUID> oldestFirst = insertMany(other, mine, 30);

        assertList(ok(get(TRANSFERS)), oldestFirst.reversed().subList(0, 20), true);
    }

    /** The limit counts for all accounts and both directions together. */
    @Test
    void mixesAccountsAndDirectionsNewestFirst() {
        List<UUID> oldestFirst = new ArrayList<>();
        for (int i = 0; i < 24; i += 4) {
            oldestFirst.add(insert(mine, other, "PENDING", NOON.plusSeconds(i)));
            oldestFirst.add(insert(other, mySecond, "COMPLETED", NOON.plusSeconds(i + 1)));
            oldestFirst.add(insert(mySecond, stranger, "REJECTED", NOON.plusSeconds(i + 2)));
            oldestFirst.add(insert(stranger, mine, "COMPLETED", NOON.plusSeconds(i + 3)));
        }

        assertList(ok(get(TRANSFERS)), oldestFirst.reversed().subList(0, 20), true);
    }

    /** As text, because Java compares the halves of a UUID as signed numbers and PostgreSQL does not. */
    @Test
    void ordersPaymentsOfTheSameMomentByTheirId() {
        List<UUID> newestFirst = Stream.concat(
                        IntStream.range(0, 12).mapToObj(i -> insert(mine, other, "PENDING", NOON)),
                        IntStream.range(0, 12).mapToObj(i -> insert(other, mySecond, "COMPLETED", NOON)))
                .sorted(Comparator.comparing(UUID::toString).reversed()).toList();

        for (int i = 0; i < 3; i++) {
            assertList(ok(get(TRANSFERS)), newestFirst.subList(0, 20), true);
        }
    }

    /** More than the limit of each half, so that each half has to order them by ID itself. */
    @Test
    void picksTheHighestIdsOfManyPaymentsSentAtTheSameMoment() {
        assertHighestIdsAreListed(mine, other);
    }

    @Test
    void picksTheHighestIdsOfManyPaymentsReceivedAtTheSameMoment() {
        assertHighestIdsAreListed(other, mine);
    }

    @Test
    void aPaymentBetweenTwoOwnAccountsAppearsInBothDirections() {
        UUID id = insert(mine, mySecond, "IN_REVIEW", NOON);
        assertThat(ok(get(TRANSFERS)).get("transfers").findValuesAsString("direction")).containsExactly("SENT");

        complete(id, mySecond, NOON.plusSeconds(60));

        JsonNode both = ok(get(TRANSFERS)).get("transfers");
        assertThat(ids(both)).containsExactly(id, id);
        assertThat(both.findValuesAsString("direction")).containsExactly("RECEIVED", "SENT");
        assertThat(both.findValuesAsString("accountId"))
                .containsExactly(mySecond.id().toString(), mine.id().toString());
        assertThat(both.findValuesAsString("otherAccountNumber")).containsExactly(masked(mine), masked(mySecond));
        assertThat(both.findValuesAsString("occurredAt"))
                .containsExactly("2026-01-15T12:01:00Z", "2026-01-15T12:00:00Z");
    }

    @Test
    void neverShowsPaymentsBetweenOtherCustomers() {
        insert(other, stranger, "COMPLETED", NOON);
        insert(stranger, other, "PENDING", NOON);

        assertList(ok(get(TRANSFERS)), List.of(), false);
        assertThat(ids(ok(get(TRANSFERS, customerToken(other.owner()))).get("transfers"))).hasSize(1);
    }

    @Test
    void aUserIdInTheAddressChangesNothing() {
        insert(other, stranger, "COMPLETED", NOON);
        String query = "?userId=" + other.owner() + "&ownerId=" + other.owner() + "&accountId=" + other.id();

        assertThat(get(ACCOUNTS + query).body()).isEqualTo(get(ACCOUNTS).body()).doesNotContain(other.id().toString());
        assertList(ok(get(TRANSFERS + query)), List.of(), false);
    }

    @Test
    void aCustomerWithoutAccountsGetsEmptyLists() {
        String nobody = customerToken(UUID.randomUUID());

        assertThat(ok(get(ACCOUNTS, nobody))).isEqualTo(JSON.readTree("{\"accounts\":[]}"));
        assertThat(ok(get(TRANSFERS, nobody))).isEqualTo(JSON.readTree("{\"transfers\":[],\"hasMore\":false}"));
    }

    @Test
    void readingYourOwnListsIsNotRecorded() {
        insert(mine, other, "PENDING", NOON);

        ok(get(ACCOUNTS));
        ok(get(TRANSFERS));

        assertThat(db.sql("SELECT count(*) FROM audit_log WHERE actor = ?").param(customer.toString())
                .query(Integer.class).single()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {ACCOUNTS, TRANSFERS})
    void refusesAnUnknownVersion(String path) {
        var request = as(customerToken(customer), uri(path));

        assertThat(send(request.copy().header("API-Version", "1").build()).statusCode()).isEqualTo(200);
        HttpResponse<String> refused = send(request.header("API-Version", "2").build());
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.headers().firstValue("Content-Type")).contains("application/problem+json");
    }

    private List<UUID> insertMany(TestAccount sender, TestAccount recipient, int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> insert(sender, recipient, "COMPLETED", NOON.plusSeconds(i))).toList();
    }

    /** A completed one arrives at the moment it was requested. */
    private UUID insert(TestAccount sender, TestAccount recipient, String status, Instant requestedAt) {
        UUID id = UUID.randomUUID();
        insert(id, sender, recipient, status, requestedAt);
        if (status.equals("COMPLETED")) {
            credit(id, recipient, requestedAt);
        }
        return id;
    }

    /** Straight into the table, because a test here chooses the status and the time. No money moves. */
    private void insert(UUID id, TestAccount sender, TestAccount recipient, String status, Instant requestedAt) {
        db.sql("""
                INSERT INTO transfers
                    (id, sender_account_id, recipient_account_id, amount, status, idempotency_key, created_at)
                VALUES (?, ?, ?, 10.00, ?, ?, ?::timestamptz)""")
                .params(id, sender.id(), recipient.id(), status, newKey(), requestedAt.toString()).update();
    }

    private void complete(UUID id, TestAccount recipient, Instant arrivedAt) {
        db.sql("UPDATE transfers SET status = 'COMPLETED' WHERE id = ?").param(id).update();
        credit(id, recipient, arrivedAt);
    }

    private void credit(UUID id, TestAccount account, Instant arrivedAt) {
        db.sql("""
                INSERT INTO ledger_entries (transfer_id, account_id, direction, amount, created_at)
                VALUES (?, ?, 'CREDIT', 10.00, ?::timestamptz)""").params(id, account.id(), arrivedAt.toString()).update();
    }

    /** The real way, as after fraud's decision. */
    private void approve(UUID id) {
        settlements.settle(new FraudDecision(UUID.randomUUID(), UUID.randomUUID(), id, other.id(), mine.id(),
                new Money(new BigDecimal("10.00")), Decision.APPROVE));
    }

    private String time(String query, UUID id) {
        return db.sql(query).param(id).query(OffsetDateTime.class).single().toInstant().toString();
    }

    /**
     * The indexes end in the ID, so reading them backwards gives the right order even if the query forgets to ask for
     * it. Without them, only the query itself can put the IDs in order. The settings do not change a plan that
     * PostgreSQL already keeps for this query, so it has to make a new one.
     */
    private void assertHighestIdsAreListed(TestAccount sender, TestAccount recipient) {
        List<UUID> highestFirst = IntStream.range(0, 30).mapToObj(i -> insert(sender, recipient, "COMPLETED", NOON))
                .sorted(Comparator.comparing(UUID::toString).reversed()).toList();

        TransferListResponse answer = transaction.execute(status -> {
            db.sql("SET LOCAL plan_cache_mode = force_custom_plan").update();
            db.sql("SET LOCAL enable_indexscan = off").update();
            db.sql("SET LOCAL enable_indexonlyscan = off").update();
            return transfers.listNewest(customer);
        });

        assertThat(answer.transfers()).extracting(ListedTransferResponse::id)
                .containsExactlyElementsOf(highestFirst.subList(0, 20));
        assertThat(answer.hasMore()).isTrue();
        assertList(ok(get(TRANSFERS)), highestFirst.subList(0, 20), true);
    }

    private static void assertList(JsonNode answer, List<UUID> expected, boolean hasMore) {
        assertThat(ids(answer.get("transfers"))).containsExactlyElementsOf(expected);
        assertThat(answer.get("hasMore").asBoolean()).isEqualTo(hasMore);
    }

    private static JsonNode ok(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    private static List<UUID> ids(JsonNode list) {
        return list.valueStream().map(entry -> UUID.fromString(entry.get("id").asString())).toList();
    }

    private static String masked(TestAccount account) {
        return "******" + account.number().substring(6);
    }
}
