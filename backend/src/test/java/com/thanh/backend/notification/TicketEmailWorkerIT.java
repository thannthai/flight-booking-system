package com.thanh.backend.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thanh.backend.AbstractIntegrationTest;
import com.thanh.backend.notification.repository.NotificationDeliveryStore;
import com.thanh.backend.notification.service.TicketEmailOutbox;
import com.thanh.backend.notification.service.TicketEmailWorker;
import com.thanh.backend.payment.service.PayOSGatewayService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

class TicketEmailWorkerIT extends AbstractIntegrationTest {
    private static final String RECIPIENT = "traveler@example.invalid";
    private static final GenericContainer<?> MAILPIT = new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.27.4"))
            .withEnv("MP_ENABLE_CHAOS", "true")
            .withEnv("MP_DISABLE_VERSION_CHECK", "true")
            .withExposedPorts(1025, 8025);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static {
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void mailProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("app.notification.from", () -> "tickets@example.invalid");
        registry.add("app.notification.poll-interval", () -> "PT24H"); // Drive real polls explicitly.
        registry.add("app.notification.max-attempts", () -> 3);
    }

    @Autowired TicketEmailWorker worker;
    @Autowired TicketEmailOutbox outbox;
    @Autowired NotificationDeliveryStore store;
    @Autowired TransactionTemplate tx;
    @Autowired ObjectMapper json;
    @Autowired MeterRegistry metrics;
    @MockitoBean PayOSGatewayService gateway;

    private long booking, delivery;

    @BeforeEach
    void fixture() throws Exception {
        api("PUT", "/api/v1/chaos", "{}");
        api("DELETE", "/api/v1/messages", "{}");
        long user = insert("""
                INSERT INTO users(email,password_hash,full_name,phone,role)
                VALUES ('account@example.invalid','dummy','Account','0900000390','ROLE_USER')
                """);
        booking = insert("""
                INSERT INTO booking(pnr,user_id,contact_email,trip_type,base_amount,tax_amount,discount_amount,total_amount,status,payment_deadline)
                VALUES ('EMAIL-123',?,?,'ONE_WAY',1650000,0,0,1650000,'COMPLETED',now()+interval '15 minutes')
                """, user, RECIPIENT);
        jdbcTemplate.update("""
                INSERT INTO payments(booking_id,provider,amount,status,order_code,refund_status)
                VALUES (?,'DEMO',1650000,'SUCCESS',390,'NONE')
                """, booking);
        long airline = insert("INSERT INTO airlines(code,name) VALUES ('EM','Test Air')");
        long plane = insert("""
                INSERT INTO aircrafts(airline_code_id,model,total_seats,economy_seats,registration_no)
                VALUES (?,'Test',1,1,'EMAIL-001')
                """, airline);
        jdbcTemplate.update("""
                INSERT INTO airports(iata_code,name,city,country,timezone)
                VALUES ('EMA','Origin','Origin','Vietnam','Asia/Ho_Chi_Minh'),
                       ('EMB','Destination','Destination','Japan','Asia/Tokyo')
                """);
        long flight = insert("""
                INSERT INTO flights(flight_no,airline_code_id,aircraft_id,origin_iata_id,dest_iata_id,departure_time,arrival_time,base_price,source)
                VALUES ('EM001',?,?,(SELECT id FROM airports WHERE iata_code='EMA'),(SELECT id FROM airports WHERE iata_code='EMB'),
                        '2027-01-12 02:00+00','2027-01-12 08:00+00',1650000,'MANUAL')
                """, airline, plane);
        long leg = insert("INSERT INTO booking_legs(booking_id,flight_id,leg_order,direction) VALUES (?,?,1,'OUTBOUND')", booking, flight);
        long seat = insert("""
                INSERT INTO flight_seats(flight_id,seat_no,cabin_class,status,price)
                VALUES (?,'1A','ECONOMY','BOOKED',1650000)
                """, flight);
        long passenger = insert("""
                INSERT INTO passengers(user_id,full_name,date_of_birth,gender,nationality)
                VALUES (?,'Khách & <test>','1990-01-01','MALE','Vietnam')
                """, user);
        jdbcTemplate.update("""
                INSERT INTO passenger_documents(passenger_id,identity_type,identity_number)
                VALUES (?,'PASSPORT','PRIVATE-DOCUMENT')
                """, passenger);
        jdbcTemplate.update("""
                INSERT INTO tickets(booking_id,booking_leg_id,passenger_id,flight_seat_id,passenger_type,price,status)
                VALUES (?,?,?,?,'ADULT',1650000,'ISSUED')
                """, booking, leg, passenger, seat);
        tx.executeWithoutResult(status -> {
            outbox.enqueue(booking, user, RECIPIENT, "EMAIL-123", new BigDecimal("1650000"));
            outbox.enqueue(booking, user, "changed@example.invalid", "SHOULD-NOT-REPLACE", BigDecimal.ONE);
        });
        delivery = jdbcTemplate.queryForObject("SELECT id FROM notifications WHERE booking_id=?", Long.class, booking);
    }

    @Test
    void sendsExactlyOneMultipartEmailFromTheOriginalSnapshot() throws Exception {
        double before = metric("sent");
        jdbcTemplate.update("UPDATE booking SET contact_email='changed@example.invalid' WHERE id=?", booking);
        worker.poll();
        worker.poll();

        assertState("SENT", 1);
        assertThat(jdbcTemplate.queryForObject("SELECT sent_at IS NOT NULL FROM notifications WHERE id=?",
                Boolean.class, delivery)).isTrue();
        assertThat(metric("sent")).isEqualTo(before + 1);
        var messages = messages();
        assertThat(messages.size()).isEqualTo(1);
        var mail = api("GET", "/api/v1/message/" + messages.get(0).path("ID").asText(), null);
        assertThat(mail.path("To").get(0).path("Address").asText()).isEqualTo(RECIPIENT);
        assertThat(mail.path("MessageID").asText()).contains("ticket-issued-" + delivery + "@skyway.invalid");
        assertThat(mail.path("Text").asText()).contains("EMAIL-123", "EMA → EMB", "EM001", "1A", "1.650.000 VND",
                "12/01/2027 09:00 +07:00", "12/01/2027 17:00 +09:00", "Khách & <test>")
                .doesNotContain("PRIVATE-DOCUMENT");
        assertThat(mail.path("HTML").asText()).contains("EMAIL-123", "Kh&aacute;ch &amp; &lt;test&gt;")
                .doesNotContain("PRIVATE-DOCUMENT");
    }

    @Test
    void smtpRefusalBacksOffAndExhaustsAttemptsWithoutChangingBusinessState() throws Exception {
        api("PUT", "/api/v1/chaos", """
                {"Recipient":{"ErrorCode":451,"Probability":100}}
                """);
        double retries = metric("retry"), failures = metric("failed");
        worker.poll();
        assertState("PENDING", 1);
        assertBackoff(15);
        worker.poll();
        assertState("PENDING", 1);
        makeDue();
        worker.poll();
        assertState("PENDING", 2);
        assertBackoff(30);
        makeDue();
        worker.poll();
        assertState("FAILED", 3);
        assertThat(metric("retry")).isEqualTo(retries + 2);
        assertThat(metric("failed")).isEqualTo(failures + 1);
        assertThat(messages().size()).isZero();
        assertBusinessUnchanged();
    }

    @Test
    void retrySendsAfterSmtpAcceptsAgain() throws Exception {
        api("PUT", "/api/v1/chaos", """
                {"Recipient":{"ErrorCode":451,"Probability":100}}
                """);
        worker.poll();
        assertState("PENDING", 1);
        assertBusinessUnchanged();
        api("PUT", "/api/v1/chaos", "{}");
        makeDue();
        worker.poll();
        assertState("SENT", 2);
        assertThat(messages().size()).isEqualTo(1);
        assertBusinessUnchanged();
    }

    @Test
    void competingPollsUseIndependentTransactionsAndSendOnlyOnce() throws Exception {
        var start = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> { start.await(5, TimeUnit.SECONDS); worker.poll(); return null; });
            var second = workers.submit(() -> { start.await(5, TimeUnit.SECONDS); worker.poll(); return null; });
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertState("SENT", 1);
        assertThat(messages().size()).isEqualTo(1);
    }

    @Test
    void expiredClaimIsReclaimedAndOldAttemptCannotFinalizeIt() throws Exception {
        var stale = store.claim(1, 3, Duration.ofMinutes(2)).getFirst();
        expireLease();
        var replacement = store.claim(1, 3, Duration.ofMinutes(2)).getFirst();
        assertThat(replacement.attempt()).isEqualTo(2);
        assertThat(store.sent(stale)).isFalse();
        expireLease();
        worker.poll();
        assertState("SENT", 3);
        assertThat(messages().size()).isEqualTo(1);
    }

    private void assertBusinessUnchanged() {
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM booking WHERE id=?", String.class, booking))
                .isEqualTo("COMPLETED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM payments WHERE booking_id=?", String.class, booking))
                .isEqualTo("SUCCESS");
        verifyNoInteractions(gateway);
    }

    private void assertState(String status, int attempts) {
        assertThat(jdbcTemplate.queryForMap("SELECT status, attempts, locked_until FROM notifications WHERE id=?", delivery))
                .containsEntry("status", status).containsEntry("attempts", attempts).containsEntry("locked_until", null);
    }

    private void assertBackoff(int seconds) {
        assertThat(jdbcTemplate.queryForObject("""
                SELECT extract(epoch FROM next_attempt_at - updated_at)::int FROM notifications WHERE id=?
                """, Integer.class, delivery)).isEqualTo(seconds);
    }

    private void makeDue() {
        jdbcTemplate.update("UPDATE notifications SET next_attempt_at=now() WHERE id=?", delivery);
    }

    private void expireLease() {
        jdbcTemplate.update("UPDATE notifications SET locked_until=now()-interval '1 second' WHERE id=?", delivery);
    }

    private double metric(String outcome) {
        var counter = metrics.find("notification." + outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private long insert(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql + " RETURNING id", Long.class, args);
    }

    private JsonNode messages() throws Exception {
        return api("GET", "/api/v1/messages", null).path("messages");
    }

    private JsonNode api(String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isBetween(200, 299);
        return method.equals("GET") ? json.readTree(response.body()) : null;
    }
}
