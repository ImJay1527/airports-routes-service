package pt.isep.sidis.airports.ops;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** WP2: Prometheus can scrape request rate, errors and latency buckets without a token. */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability // Spring Boot turns metrics export off in tests unless asked
class PrometheusMetricsTest {

    @Autowired private MockMvc mockMvc;

    @Test
    void exposesHttpLatencyHistogramTaggedWithServiceAndInstance() throws Exception {
        mockMvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk()); // generate one request

        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("http_server_requests_seconds_bucket")))
                .andExpect(content().string(containsString("application=\"airports-routes-service\"")))
                .andExpect(content().string(containsString("instance=\"instance1\"")));
    }
}
