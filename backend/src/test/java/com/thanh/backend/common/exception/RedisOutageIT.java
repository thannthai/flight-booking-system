package com.thanh.backend.common.exception;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thanh.backend.AbstractIntegrationTest;
import com.thanh.backend.aircraft.entity.Aircraft;
import com.thanh.backend.aircraft.repository.AircraftRepository;
import com.thanh.backend.airline.entity.Airline;
import com.thanh.backend.airline.repository.AirlineRepository;
import com.thanh.backend.airport.entity.Airport;
import com.thanh.backend.airport.repository.AirportRepository;
import com.thanh.backend.auth.entity.User;
import com.thanh.backend.auth.enums.UserRole;
import com.thanh.backend.auth.repository.UserRepository;
import com.thanh.backend.auth.security.JwtProvider;
import com.thanh.backend.booking.dto.request.CreateBookingRequest;
import com.thanh.backend.booking.dto.request.HoldSeatsRequest;
import com.thanh.backend.booking.service.BookingService;
import com.thanh.backend.flight.entity.Flight;
import com.thanh.backend.flight.entity.FlightSeat;
import com.thanh.backend.flight.enums.CabinClass;
import com.thanh.backend.flight.enums.FlightSource;
import com.thanh.backend.flight.enums.FlightStatus;
import com.thanh.backend.flight.enums.SeatStatus;
import com.thanh.backend.flight.repository.FlightRepository;
import com.thanh.backend.flight.repository.FlightSeatRepository;
import com.thanh.backend.testsupport.FaultyTcpProxy;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.time.ZoneOffset;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a client sees when Redis is unreachable, against the real application and a real Redis. The application talks
 * to Redis through {@link FaultyTcpProxy}, so an outage can be injected (host gone, or hung peer) and healed without
 * touching the Redis container that every other integration test shares.
 */
class RedisOutageIT extends AbstractIntegrationTest {

    private static final FaultyTcpProxy PROXY = new FaultyTcpProxy(redis.getHost(), redis.getMappedPort(6379));
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    // The base class already sets host/port and its value wins over a same-named key here, so use the URL form,
    // which Spring Boot prefers over host/port. The first test proves the override really took effect.
    @DynamicPropertySource
    static void redisThroughProxy(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.url", () -> "redis://127.0.0.1:" + PROXY.port());
    }

    @Value("${local.server.port}")
    private int apiPort;
    @Autowired private LettuceConnectionFactory redisFactory;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UserRepository userRepository;
    @Autowired private FlightRepository flightRepository;
    @Autowired private FlightSeatRepository seatRepository;
    @Autowired private AirportRepository airportRepository;
    @Autowired private AirlineRepository airlineRepository;
    @Autowired private AircraftRepository aircraftRepository;
    @Autowired private DataSource dataSource;
    @Autowired private BookingService bookingService;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private User user;
    private String token;
    private Flight flight;
    private FlightSeat seat;

    @BeforeEach
    void fixture() {
        PROXY.forward();
        user = userRepository.save(User.builder()
                .email("outage_" + System.nanoTime() + "@test.com")
                .passwordHash(passwordEncoder.encode("Passw0rd!x"))
                .fullName("Outage User")
                .phone("09" + String.format("%08d", Math.abs((int) (System.nanoTime() % 100000000))))
                .role(UserRole.ROLE_USER)
                .build());
        token = jwtProvider.generateAccessToken(user);

        Airport origin = airportRepository.findByIataCode("SGN").orElseGet(() -> airportRepository.save(Airport.builder()
                .iataCode("SGN").name("Tan Son Nhat").city("Ho Chi Minh").country("Vietnam").timezone("Asia/Ho_Chi_Minh").build()));
        Airport dest = airportRepository.findByIataCode("HAN").orElseGet(() -> airportRepository.save(Airport.builder()
                .iataCode("HAN").name("Noi Bai").city("Ha Noi").country("Vietnam").timezone("Asia/Ho_Chi_Minh").build()));
        Airline airline = airlineRepository.findByCode("VN").orElseGet(() -> airlineRepository.save(Airline.builder()
                .code("VN").name("Vietnam Airlines").build()));
        Aircraft aircraft = aircraftRepository.save(Aircraft.builder().airline(airline).model("A321")
                .registrationNo("VN-A" + String.format("%04d", Math.abs((int) (System.nanoTime() % 10000))))
                .totalSeats(180).economySeats(160).businessSeats(20).build());
        flight = flightRepository.save(Flight.builder().flightNo("VN" + (100 + (int) (System.nanoTime() % 800)))
                .airline(airline).aircraft(aircraft).origin(origin).dest(dest)
                .departureTime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(2))
                .arrivalTime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).plusHours(2))
                .status(FlightStatus.SCHEDULED).basePrice(new BigDecimal("1500000")).source(FlightSource.MANUAL).build());
        seat = seatRepository.save(FlightSeat.builder().flight(flight).seatNo("12A").cabinClass(CabinClass.ECONOMY)
                .status(SeatStatus.AVAILABLE).price(new BigDecimal("1500000")).build());
    }

    // Runs before the base class cleanup, which flushes Redis through the same proxy.
    @AfterEach
    void healRedis() {
        PROXY.forward();
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(500)).until(() -> {
            try {
                redisTemplate.opsForValue().get("outage-heal-probe");
                return true;
            } catch (RuntimeException stillDown) {
                return false;
            }
        });
    }

    private record Reply(int status, long millis, JsonNode body, String retryAfter) { }

    private Reply send(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + apiPort + path))
                .timeout(Duration.ofSeconds(30));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (json != null) builder.header("Content-Type", "application/json");
        builder.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        long start = System.nanoTime();
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        long millis = (System.nanoTime() - start) / 1_000_000;
        JsonNode body = response.body().isBlank() ? null : JSON.readTree(response.body());
        return new Reply(response.statusCode(), millis, body, response.headers().firstValue("Retry-After").orElse(null));
    }

    private static void assertServiceUnavailable(Reply reply, long maxMillis) {
        assertEquals(503, reply.status(), "body=" + reply.body());
        assertEquals("SERVICE_UNAVAILABLE", reply.body().path("errorCode").asText());
        assertEquals("5", reply.retryAfter());
        assertTrue(reply.millis() < maxMillis, "answered in " + reply.millis() + " ms, expected < " + maxMillis);
    }

    private int activeConnections() throws Exception {
        return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
    }

    private String bookingJson() {
        return """
                {"tripType":"ONE_WAY","flightIds":[%d],
                 "contactInfo":{"fullName":"Out Age","email":"o@test.com","phone":"0900000000"},
                 "passengers":[{"fullName":"Out Age","dateOfBirth":"1990-01-01","gender":"MALE","nationality":"VNM",
                   "passengerType":"ADULT","identityType":"CITIZEN_ID","identityNumber":"%d","identityExpiry":"2040-01-01"}],
                 "seatSelections":[{"flightSeatId":%d,"flightId":%d,"passengerIndex":0}]}
                """.formatted(flight.getId(), 100000000000L + (System.nanoTime() % 1000000), seat.getId(), flight.getId());
    }

    @Test
    void applicationReallyTalksToRedisThroughTheProxy() throws Exception {
        assertEquals(PROXY.port(), redisFactory.getPort(), "the property override must take effect");
        Reply reply = send("GET", "/api/v1/bookings/my", token, null);
        assertEquals(200, reply.status(), "body=" + reply.body());
        assertTrue(PROXY.acceptedConnections() > 0, "traffic must have crossed the proxy");
    }

    @Test
    void filter_hostGone_authenticatedRequestsAre503QuicklyAndPublicReadsKeepWorking() throws Exception {
        send("GET", "/api/v1/bookings/my", token, null); // establish the connection first
        PROXY.refuse();

        assertServiceUnavailable(send("GET", "/api/v1/bookings/my", token, null), 5_000);
        Reply publicRead = send("GET", "/api/v1/flights/" + flight.getId() + "/seats", null, null);
        assertEquals(200, publicRead.status());
        assertTrue(publicRead.millis() < 2_000);
    }

    @Test
    void filter_hungPeer_authenticatedRequestsAre503WithinTheCommandTimeout() throws Exception {
        send("GET", "/api/v1/bookings/my", token, null);
        PROXY.blackhole();

        assertServiceUnavailable(send("GET", "/api/v1/bookings/my", token, null), 5_000);
        assertEquals(200, send("GET", "/api/v1/flights/" + flight.getId() + "/seats", null, null).status());
    }

    @Test
    void filter_hungPeer_holdRequestIs503AndRecovers() throws Exception {
        send("GET", "/api/v1/bookings/my", token, null);
        PROXY.blackhole();

        String body = "{\"seatIds\":[" + seat.getId() + "]}";
        assertServiceUnavailable(send("POST", "/api/v1/bookings/hold-seats", token, body), 10_000);

        FlightSeat unchanged = seatRepository.findById(seat.getId()).orElseThrow();
        assertEquals(SeatStatus.AVAILABLE, unchanged.getStatus());
        assertNull(unchanged.getHeldByUser());
        await().atMost(Duration.ofSeconds(10)).until(() -> activeConnections() == 0);

        PROXY.forward();
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
            Reply retry = send("POST", "/api/v1/bookings/hold-seats", token, body);
            assertEquals(200, retry.status(), "body=" + retry.body());
        });
        assertNotNull(redisTemplate.opsForValue().get("hold:seat:" + seat.getId()));
    }

    @Test
    void filter_hungPeer_createBookingRequestIs503AndSucceedsAfterRecovery() throws Exception {
        String hold = "{\"seatIds\":[" + seat.getId() + "]}";
        assertEquals(200, send("POST", "/api/v1/bookings/hold-seats", token, hold).status());
        PROXY.blackhole();

        assertServiceUnavailable(send("POST", "/api/v1/bookings", token, bookingJson()), 10_000);

        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM booking", Integer.class));
        assertEquals(SeatStatus.HELD, seatRepository.findById(seat.getId()).orElseThrow().getStatus());

        PROXY.forward();
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
            Reply retry = send("POST", "/api/v1/bookings", token, bookingJson());
            assertEquals(201, retry.status(), "body=" + retry.body());
        });
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM booking", Integer.class));
    }

    @Test
    void hungPeer_loginAndRefreshAre503NotInternalErrors() throws Exception {
        String credentials = "{\"email\":\"" + user.getEmail() + "\",\"password\":\"Passw0rd!x\"}";
        HttpResponse<String> login = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + apiPort + "/api/v1/auth/login"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(credentials)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, login.statusCode(), login.body());
        String cookie = login.headers().allValues("Set-Cookie").stream().map(c -> c.split(";", 2)[0]).findFirst().orElseThrow();

        PROXY.blackhole();

        long start = System.nanoTime();
        HttpResponse<String> failedLogin = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + apiPort + "/api/v1/auth/login"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(credentials)).build(),
                HttpResponse.BodyHandlers.ofString());
        long loginMillis = (System.nanoTime() - start) / 1_000_000;
        HttpResponse<String> refresh = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + apiPort + "/api/v1/auth/refresh"))
                .header("Cookie", cookie).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(503, failedLogin.statusCode(), failedLogin.body());
        assertEquals(503, refresh.statusCode(), refresh.body());
        assertTrue(loginMillis < 15_000, "login answered in " + loginMillis + " ms");
    }

    @Test
    void unknownUrlsAndBadRequestsAreClientErrorsNotInternalErrors() throws Exception {
        Reply unknown = send("GET", "/api/v1/flights/" + flight.getId() + "/nope", null, null);
        assertEquals(404, unknown.status());
        assertEquals("NOT_FOUND", unknown.body().path("errorCode").asText());

        Reply wrongMethod = send("DELETE", "/api/v1/flights/" + flight.getId() + "/seats", token, null);
        assertEquals(405, wrongMethod.status());

        Reply badId = send("GET", "/api/v1/flights/abc/seats", null, null);
        assertEquals(400, badId.status());
        assertEquals("INVALID_INPUT", badId.body().path("errorCode").asText());
    }

    // ---- Service level: these bypass the JWT filter (which already answers 503 at the blacklist check) so the
    // ---- hold and booking code itself meets a hung Redis.

    private static void assertOutage(Throwable error) {
        assertTrue(RedisOutage.isOutage(error), "expected a Redis outage the handler maps to 503, got " + error);
    }

    private User extraUser(String tag) {
        return userRepository.save(User.builder()
                .email(tag + "_" + System.nanoTime() + "@test.com").passwordHash("x").fullName(tag)
                .phone("08" + String.format("%08d", Math.abs((int) (System.nanoTime() % 100000000))))
                .role(UserRole.ROLE_USER).build());
    }

    @Test
    void service_hungPeer_holdSeatsFailsFastAndLeavesNothingBehind() throws Exception {
        redisTemplate.opsForValue().get("warm-up");
        PROXY.blackhole();

        long start = System.nanoTime();
        Exception error = assertThrows(Exception.class, () -> bookingService.holdSeats(user,
                HoldSeatsRequest.builder().seatIds(List.of(seat.getId())).build()));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertOutage(error);
        assertTrue(millis < 8_000, "failed after " + millis + " ms");
        FlightSeat unchanged = seatRepository.findById(seat.getId()).orElseThrow();
        assertEquals(SeatStatus.AVAILABLE, unchanged.getStatus());
        assertNull(unchanged.getHeldByUser());
        await().atMost(Duration.ofSeconds(10)).until(() -> activeConnections() == 0);

        PROXY.forward();
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                assertNull(redisTemplate.opsForValue().get("hold:seat:" + seat.getId()), "no orphan lease may remain"));
        // and the seat is holdable again
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
                bookingService.holdSeats(user, HoldSeatsRequest.builder().seatIds(List.of(seat.getId())).build()));
    }

    @Test
    void service_hungPeer_createBookingRollsBackCompletely() throws Exception {
        bookingService.holdSeats(user, HoldSeatsRequest.builder().seatIds(List.of(seat.getId())).build());
        PROXY.blackhole();

        CreateBookingRequest request = JSON.readValue(bookingJson(), CreateBookingRequest.class);
        long start = System.nanoTime();
        Exception error = assertThrows(Exception.class, () -> bookingService.createBooking(user, request));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertOutage(error);
        assertTrue(millis < 8_000, "failed after " + millis + " ms");
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM booking", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM tickets", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM passengers", Integer.class));
        assertEquals(SeatStatus.HELD, seatRepository.findById(seat.getId()).orElseThrow().getStatus());
        await().atMost(Duration.ofSeconds(10)).until(() -> activeConnections() == 0);
    }

    @Test
    void service_hungPeer_concurrentHoldsAboveThePoolSizeAllFailFastWithoutPoolTimeouts() throws Exception {
        int callers = 15; // pool size is 10
        List<User> users = new ArrayList<>();
        List<FlightSeat> seats = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            users.add(extraUser("burst" + i));
            seats.add(seatRepository.save(FlightSeat.builder().flight(flight).seatNo("30" + (char) ('A' + i))
                    .cabinClass(CabinClass.ECONOMY).status(SeatStatus.AVAILABLE).price(new BigDecimal("1500000")).build()));
        }
        redisTemplate.opsForValue().get("warm-up");
        PROXY.blackhole();

        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            long start = System.nanoTime();
            List<Future<Throwable>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                int index = i;
                results.add(pool.submit(() -> {
                    try {
                        bookingService.holdSeats(users.get(index),
                                HoldSeatsRequest.builder().seatIds(List.of(seats.get(index).getId())).build());
                        return null;
                    } catch (Throwable error) {
                        return error;
                    }
                }));
            }
            for (Future<Throwable> result : results) {
                Throwable error = result.get(20, TimeUnit.SECONDS);
                assertNotNull(error, "a hold must not succeed while Redis is unreachable");
                assertOutage(error); // a Hikari connection timeout (30 s) would not be an outage and fails here
            }
            long millis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(millis < 12_000, "all callers answered after " + millis + " ms");
        } finally {
            pool.shutdownNow();
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> activeConnections() == 0);
        for (FlightSeat s : seats) {
            assertEquals(SeatStatus.AVAILABLE, seatRepository.findById(s.getId()).orElseThrow().getStatus());
        }
    }

    @Test
    void filter_connectionDroppedWhileACommandIsInFlightIsStill503() throws Exception {
        send("GET", "/api/v1/bookings/my", token, null);
        PROXY.blackhole();
        CompletableFuture<Reply> inFlight = CompletableFuture.supplyAsync(() -> {
            try {
                return send("GET", "/api/v1/bookings/my", token, null);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Thread.sleep(300); // the command is now waiting for a reply that never comes
        PROXY.refuse();   // ... and the connection is cut under it

        Reply reply = inFlight.get(20, TimeUnit.SECONDS);
        assertServiceUnavailable(reply, 8_000);
    }
}
