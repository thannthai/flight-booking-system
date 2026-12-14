package com.thanh.backend.flight.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thanh.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Locks the public read contract: the full JSON bodies of flight search, flight detail and the seat map for a fixed
 * fixture, compared with files under src/test/resources/contract. Ids and timestamps are masked (they depend on test
 * order and the clock); everything else must be identical, so a query rewrite cannot change what clients receive.
 * Regenerate deliberately with -Dcontract.update=true after an intended contract change.
 */
class FlightReadContractIT extends AbstractIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path DIR = Path.of("src/test/resources/contract");

    @Value("${local.server.port}")
    private int port;
    private final HttpClient client = HttpClient.newHttpClient();
    private long flightId;

    @BeforeEach
    void fixture() {
        jdbcTemplate.update("INSERT INTO airports(iata_code,name,city,country,timezone,latitude,longitude) VALUES "
                + "('CGA','Contract Origin','Origin City','Vietnam','Asia/Ho_Chi_Minh',10.5,106.5),"
                + "('CGB','Contract Dest','Dest City','Vietnam','Asia/Ho_Chi_Minh',21.0,105.5)");
        long airline = id("INSERT INTO airlines(code,name,logo_url,free_baggage,extra_baggage_fee) VALUES ('CG','Contract Air','http://logo/cg.png',true,150000)");
        long aircraft = id("INSERT INTO aircrafts(airline_code_id,model,total_seats,business_seats,economy_seats,registration_no) VALUES (" + airline + ",'CG-320',6,2,4,'CG-REG-1')");
        flightId = id("INSERT INTO flights(flight_no,airline_code_id,aircraft_id,origin_iata_id,dest_iata_id,departure_time,arrival_time,status,base_price,source) VALUES "
                + "('CG100'," + airline + "," + aircraft + ",(SELECT id FROM airports WHERE iata_code='CGA'),(SELECT id FROM airports WHERE iata_code='CGB'),"
                + "now()+interval '5 days',now()+interval '5 days 2 hours','SCHEDULED',1234000,'MANUAL')");
        long user = id("INSERT INTO users(email,password_hash,full_name,phone,role) VALUES ('contract@example.invalid','x','Contract','0900000400','ROLE_USER')");
        jdbcTemplate.update("INSERT INTO flight_seats(flight_id,seat_no,cabin_class,status,price) VALUES (?,'1A','BUSINESS','AVAILABLE',2500000),(?,'1B','BUSINESS','BOOKED',2500000),(?,'2A','ECONOMY','AVAILABLE',1200000)", flightId, flightId, flightId);
        jdbcTemplate.update("INSERT INTO flight_seats(flight_id,seat_no,cabin_class,status,price,held_until,held_by_user) VALUES (?,'2B','ECONOMY','HELD',1200000,now()+interval '10 minutes',?)", flightId, user);
        // An expired hold must read as AVAILABLE.
        jdbcTemplate.update("INSERT INTO flight_seats(flight_id,seat_no,cabin_class,status,price,held_until,held_by_user) VALUES (?,'2C','ECONOMY','HELD',1200000,now()-interval '10 minutes',?)", flightId, user);
        jdbcTemplate.update("INSERT INTO flight_seats(flight_id,seat_no,cabin_class,status,price) VALUES (?,'2D','ECONOMY','AVAILABLE',1200000)", flightId);
    }

    private long id(String sql) {
        return jdbcTemplate.queryForObject(sql + " RETURNING id", Long.class);
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    /** Ids depend on test order and timestamps on the clock; everything else is part of the contract. */
    private static JsonNode mask(JsonNode node) {
        if (node.isObject()) {
            ObjectNode out = JSON.createObjectNode();
            Iterator<String> names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (name.equals("timestamp") || name.equals("createdAt") || name.equals("updatedAt")
                        || name.equals("departureTime") || name.equals("arrivalTime")) {
                    out.put(name, "<masked>");
                } else if (name.equals("id") || name.endsWith("Id")) {
                    out.put(name, "<id>");
                } else {
                    out.set(name, mask(node.get(name)));
                }
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = JSON.createArrayNode();
            node.forEach(child -> out.add(mask(child)));
            return out;
        }
        return node;
    }

    private void assertMatchesContract(String name, JsonNode actual) throws Exception {
        String pretty = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(mask(actual)) + "\n";
        Path file = DIR.resolve(name + ".json");
        if (Boolean.getBoolean("contract.update")) {
            Files.createDirectories(DIR);
            Files.writeString(file, pretty, StandardCharsets.UTF_8);
        }
        assertThat(Files.exists(file)).as("golden file " + file + " (generate with -Dcontract.update=true)").isTrue();
        assertThat(JSON.readTree(pretty)).isEqualTo(JSON.readTree(Files.readString(file)));
    }

    @Test
    void seatMapBodyIsUnchanged() throws Exception {
        JsonNode body = get("/api/v1/flights/" + flightId + "/seats");
        // Sanity independent of the golden file: the expired hold reads AVAILABLE, the live one stays HELD.
        assertThat(body.at("/data/seats").findValuesAsText("status")).containsExactlyInAnyOrder(
                "AVAILABLE", "BOOKED", "AVAILABLE", "HELD", "AVAILABLE", "AVAILABLE");
        assertMatchesContract("seat-map", sortSeats(body));
    }

    @Test
    void flightDetailBodyIsUnchanged() throws Exception {
        assertMatchesContract("flight-detail", get("/api/v1/flights/" + flightId));
    }

    @Test
    void searchBodyIsUnchanged() throws Exception {
        assertMatchesContract("flight-search", get("/api/v1/flights/search?origin=CGA&destination=CGB&size=5"));
    }

    @Test
    void searchByCityNameAndDateIsUnchanged() throws Exception {
        String date = java.time.LocalDate.now().plusDays(5).toString();
        assertMatchesContract("flight-search-city-date",
                get("/api/v1/flights/search?origin=Origin%20City&destination=Dest%20City&departureDate=" + date + "&size=5"));
    }

    // Seat order within a flight is not part of the contract (no ORDER BY); compare by seat number.
    private static JsonNode sortSeats(JsonNode body) {
        ObjectNode copy = body.deepCopy();
        ArrayNode seats = (ArrayNode) copy.at("/data/seats");
        java.util.List<JsonNode> list = new java.util.ArrayList<>();
        seats.forEach(list::add);
        list.sort(java.util.Comparator.comparing(n -> n.path("seatNo").asText()));
        seats.removeAll();
        list.forEach(seats::add);
        return copy;
    }
}
