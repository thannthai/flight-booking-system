package com.thanh.backend.auth.security;

import com.thanh.backend.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.TestSocketUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Prometheus is exposed only when an operator opts in (load-test stack). On a separate management port it serves
 * health and the scrape endpoint without a JWT and nothing else; on the public API port it stays authenticated.
 * Real servers on real ports: the decision depends on the connector port, which MockMvc cannot show.
 */
// @SpringBootTest switches metrics export off unless asked, and Prometheus is exactly what is under test.
@AutoConfigureObservability
@TestPropertySource(properties = "management.endpoints.web.exposure.include=health,prometheus")
class ManagementPortSecurityIT extends AbstractIntegrationTest {

    private static final int MANAGEMENT_PORT = TestSocketUtils.findAvailableTcpPort();

    @DynamicPropertySource
    static void managementPort(DynamicPropertyRegistry registry) {
        registry.add("management.server.port", () -> MANAGEMENT_PORT);
    }

    @Value("${local.server.port}")
    private int apiPort;

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> get(int port, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void scrapeEndpointIsOpenOnlyOnTheManagementPort() throws Exception {
        HttpResponse<String> scrape = get(MANAGEMENT_PORT, "/actuator/prometheus");
        assertEquals(200, scrape.statusCode(), scrape.body());
        assertTrue(scrape.body().contains("jvm_memory_used_bytes"), "Prometheus text format expected");
        assertTrue(scrape.body().contains("hikaricp_connections_max"), "Hikari pool metrics expected");

        assertEquals(401, get(apiPort, "/actuator/prometheus").statusCode(),
                "the public API port must keep requiring a JWT for the scrape path");
    }

    @Test
    void managementPortServesHealthAndNothingElse() throws Exception {
        assertEquals(200, get(MANAGEMENT_PORT, "/actuator/health").statusCode());
        for (String path : new String[]{"/actuator/env", "/actuator/metrics", "/api/v1/bookings/my",
                "/api/v1/flights/search", "/api/v1/admin/flights"}) {
            int status = get(MANAGEMENT_PORT, path).statusCode();
            assertNotEquals(200, status, path + " must not be served on the management port");
        }
    }

    @Test
    void apiPortKeepsServingPublicEndpoints() throws Exception {
        assertEquals(200, get(apiPort, "/api/v1/airports").statusCode());
        assertEquals(200, get(apiPort, "/api/v1/flights/search").statusCode());
    }
}
