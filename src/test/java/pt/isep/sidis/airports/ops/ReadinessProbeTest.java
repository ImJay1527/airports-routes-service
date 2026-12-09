package pt.isep.sidis.airports.ops;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WP2: with the broker check on and no broker reachable, the instance is alive but not ready,
 * so Kubernetes keeps it out of the Service without restarting it.
 */
@SpringBootTest(properties = {
        "RABBIT_HEALTH_ENABLED=true",
        "spring.rabbitmq.host=127.0.0.1",
        "spring.rabbitmq.port=1",            // nothing listens here: broker unreachable
        "management.endpoint.health.show-components=always"
})
@AutoConfigureMockMvc
class ReadinessProbeTest {

    @Autowired private MockMvc mockMvc;

    @Test
    void readinessIsDownWhenTheBrokerIsUnreachable() throws Exception {
        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.components.rabbit.status").value("DOWN"))
                .andExpect(jsonPath("$.components.db.status").value("UP"));
    }

    @Test
    void livenessStaysUp() throws Exception {
        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk());
    }
}
