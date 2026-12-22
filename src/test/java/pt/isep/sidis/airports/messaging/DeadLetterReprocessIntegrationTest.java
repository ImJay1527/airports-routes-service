package pt.isep.sidis.airports.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WP3: a message dead-lettered from this replica's queue can be inspected (without being consumed) and then
 * reprocessed back to that same queue. The dead letter is produced by a per-message TTL, with the listener off,
 * so the test does not depend on retry timing.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"airports.db.name=dlq_reprocess_db", "airports.instance-name=dlqtest"})
@AutoConfigureMockMvc
class DeadLetterReprocessIntegrationTest {

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-management");

    @DynamicPropertySource
    static void rabbit(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    private static final String REPLICA_QUEUE = "airports.events.dlqtest";

    @Autowired private RabbitTemplate rabbitTemplate;
    @Autowired private RabbitAdmin rabbitAdmin;
    @Autowired private MockMvc mockMvc;

    private int count(String queue) {
        QueueInformation info = rabbitAdmin.getQueueInfo(queue);
        return info != null ? info.getMessageCount() : -1;
    }

    private void waitForCount(String queue, int expected) throws InterruptedException {
        for (int i = 0; i < 50 && count(queue) != expected; i++) {
            Thread.sleep(100);
        }
        assertThat(count(queue)).isEqualTo(expected);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void deadLetterIsInspectedThenReprocessedToItsOriginalQueue() throws Exception {
        rabbitAdmin.initialize(); // declare the queues before publishing
        rabbitTemplate.send("", REPLICA_QUEUE, MessageBuilder
                .withBody("{\"routeId\":\"route-x\"}".getBytes(StandardCharsets.UTF_8))
                .setHeader("eventId", "evt-dlq-1")
                .setHeader("eventType", "RouteCreated")
                .setExpiration("1")
                .build());
        waitForCount(RabbitMQConfig.DLQ_NAME, 1);

        mockMvc.perform(get("/api/admin/dlq/" + RabbitMQConfig.DLQ_NAME))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventId").value("evt-dlq-1"))
                .andExpect(jsonPath("$[0].eventType").value("RouteCreated"))
                .andExpect(jsonPath("$[0].originalQueue").value(REPLICA_QUEUE))
                .andExpect(jsonPath("$[0].reason").value("expired"))
                .andExpect(jsonPath("$[0].payload").value("{\"routeId\":\"route-x\"}"));
        waitForCount(RabbitMQConfig.DLQ_NAME, 1); // inspecting does not consume

        mockMvc.perform(post("/api/admin/dlq/" + RabbitMQConfig.DLQ_NAME + "/reprocess"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reprocessed").value(1));
        waitForCount(RabbitMQConfig.DLQ_NAME, 0);
        waitForCount(REPLICA_QUEUE, 1);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void onlyTheServiceDeadLetterQueuesCanBeTouched() throws Exception {
        mockMvc.perform(get("/api/admin/dlq/" + REPLICA_QUEUE)).andExpect(status().isNotFound());
        mockMvc.perform(post("/api/admin/dlq/" + REPLICA_QUEUE + "/reprocess")).andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void nonAdminIsForbidden() throws Exception {
        mockMvc.perform(get("/api/admin/dlq/" + RabbitMQConfig.DLQ_NAME)).andExpect(status().isForbidden());
    }
}
