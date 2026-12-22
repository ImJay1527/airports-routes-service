package pt.isep.sidis.airports.peers;

import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import pt.isep.sidis.airports.internal.AirportInfo;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

/**
 * WP3: forwarded queries to a peer replica go through Resilience4j. A fake peer (plain HttpServer) answers with
 * whatever status the test sets and counts how many requests reached it.
 */
@SpringBootTest(properties = "airports.db.name=peer_resilience_db")
@AutoConfigureMockMvc
@AutoConfigureObservability
class PeerResilienceTest {

    private static final HttpServer peer;
    private static final AtomicInteger hits = new AtomicInteger();
    private static volatile int status = 200;
    private static volatile long delayMs = 0;

    static {
        try {
            peer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        peer.setExecutor(Executors.newCachedThreadPool());
        peer.createContext("/internal/airports/", exchange -> {
            hits.incrementAndGet();
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"iataCode\":\"FAO\",\"status\":\"OPERATIONAL\",\"certifiedModels\":[\"A320neo\"]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (status == 200) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else {
                exchange.sendResponseHeaders(status, -1);
            }
            exchange.close();
        });
        peer.start();
    }

    @DynamicPropertySource
    static void peerUrl(DynamicPropertyRegistry registry) {
        registry.add("airports.peers", () -> "http://localhost:" + peer.getAddress().getPort());
    }

    @AfterAll
    static void stopPeer() {
        peer.stop(0);
    }

    @Autowired private PeerClient peerClient;
    @Autowired private CircuitBreakerRegistry circuitBreakers;
    @Autowired private MockMvc mockMvc;

    private CircuitBreaker breaker() {
        return circuitBreakers.circuitBreaker("peer-localhost", "peer");
    }

    @BeforeEach
    void reset() {
        hits.set(0);
        status = 200;
        delayMs = 0;
        breaker().reset();
    }

    @Test
    void healthyPeerAnswersOnFirstAttempt() {
        Optional<AirportInfo> info = peerClient.fetchAirportFromPeers("FAO", "req-1");

        assertThat(info).map(AirportInfo::iataCode).contains("FAO");
        assertThat(hits.get()).isEqualTo(1);
    }

    @Test
    void serverErrorIsRetriedOnce() {
        status = 500;

        assertThat(peerClient.fetchAirportFromPeers("FAO", "req-1")).isEmpty();
        assertThat(hits.get()).isEqualTo(2);
        assertThat(breaker().getMetrics().getNumberOfFailedCalls()).isEqualTo(2);
    }

    @Test
    void notFoundIsAnAnswerNotAFault() {
        status = 404;

        assertThat(peerClient.fetchAirportFromPeers("XXX", "req-1")).isEmpty();
        assertThat(hits.get()).isEqualTo(1);
        assertThat(breaker().getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(breaker().getMetrics().getNumberOfSuccessfulCalls()).isEqualTo(1);
    }

    @Test
    void slowPeerTimesOutAfter800msPerAttempt() {
        delayMs = 2000;

        long start = System.currentTimeMillis();
        assertThat(peerClient.fetchAirportFromPeers("FAO", "req-1")).isEmpty();
        long elapsed = System.currentTimeMillis() - start;

        assertThat(hits.get()).isEqualTo(2);
        assertThat(elapsed).isLessThan(2 * 2000); // gave up on both attempts well before the peer answered
    }

    @Test
    void breakerOpensAfterRepeatedFailuresAndStopsCallingThePeer() {
        status = 500;

        for (int i = 0; i < 3; i++) {
            peerClient.fetchAirportFromPeers("FAO", "req-" + i);
        }
        // 5 failed calls (minimum-number-of-calls) at 100% failure rate open the breaker
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int hitsWhenOpened = hits.get();
        assertThat(hitsWhenOpened).isEqualTo(5);

        status = 200; // even if the peer recovers, the open breaker does not let calls through yet
        assertThat(peerClient.fetchAirportFromPeers("FAO", "req-x")).isEmpty();
        assertThat(hits.get()).isEqualTo(hitsWhenOpened);
    }

    @Test
    void breakerStateIsExportedToPrometheus() throws Exception {
        peerClient.fetchAirportFromPeers("FAO", "req-1");

        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(content().string(containsString("resilience4j_circuitbreaker_state")))
                .andExpect(content().string(containsString("name=\"peer-localhost\"")));
    }
}
