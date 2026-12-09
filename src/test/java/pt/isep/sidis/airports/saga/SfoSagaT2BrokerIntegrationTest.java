package pt.isep.sidis.airports.saga;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pt.isep.sidis.airports.messaging.RabbitMQConfig;
import pt.isep.sidis.airports.slots.repositories.DepartureSlotReservationRepository;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Step T2 through a real RabbitMQ: the test plays the SFO orchestrator, publishing commands on aisafe.events
 * and reading the replies on saga.sfo.t2.reply.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class SfoSagaT2BrokerIntegrationTest {

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-management");

    @DynamicPropertySource
    static void rabbit(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        registry.add("spring.rabbitmq.listener.simple.auto-startup", () -> "true");
        registry.add("airports.instance-name", () -> "t2test");
    }

    private static final String REPLY_QUEUE = "test.orchestrator.t2.replies";

    @Autowired private RabbitTemplate rabbitTemplate;
    @Autowired private RabbitAdmin rabbitAdmin;
    @Autowired private TopicExchange aisafeExchange;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DepartureSlotReservationRepository reservations;
    @Autowired private MeterRegistry meterRegistry;

    private void publish(String routingKey, String json) {
        Message msg = MessageBuilder.withBody(json.getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build();
        rabbitTemplate.send(RabbitMQConfig.EXCHANGE_NAME, routingKey, msg);
    }

    private JsonNode nextReply() throws Exception {
        Message m = rabbitTemplate.receive(REPLY_QUEUE, 15_000);
        assertNotNull(m, "no T2 reply within 15 s");
        return objectMapper.readTree(m.getBody());
    }

    private static String command(String sagaId, String eventId, String action, String routeId) {
        return """
                {"sagaId":"%s","eventId":"%s","step":"T2","action":"%s","routeId":"%s","flightNumber":"TP100",
                 "departure":"2026-12-23T09:30:00Z","arrival":"2026-12-23T10:30:00Z",
                 "certificationCategory":"CAT_C","minRunwayLengthMeters":2100}
                """.formatted(sagaId, eventId, action, routeId);
    }

    @Test
    void reserveRejectDuplicateAndCompensateOverTheBroker() throws Exception {
        Queue replies = new Queue(REPLY_QUEUE, false);
        rabbitAdmin.declareQueue(replies);
        rabbitAdmin.declareBinding(BindingBuilder.bind(replies).to(aisafeExchange).with(RabbitMQConfig.ROUTING_KEY_SAGA_T2_REPLY));

        // success path
        publish(RabbitMQConfig.ROUTING_KEY_SAGA_T2_COMMAND, command("b-saga-1", "b-evt-1", "ReserveSlot", "route-opo-lis"));
        JsonNode r1 = nextReply();
        assertEquals("b-saga-1", r1.get("sagaId").asText());
        assertEquals("RESERVED", r1.get("result").asText());

        // the same message again (at-least-once delivery): no second reply, still one slot
        publish(RabbitMQConfig.ROUTING_KEY_SAGA_T2_COMMAND, command("b-saga-1", "b-evt-1", "ReserveSlot", "route-opo-lis"));

        // rule R2 rejection
        publish(RabbitMQConfig.ROUTING_KEY_SAGA_T2_COMMAND, command("b-saga-2", "b-evt-2", "ReserveSlot", "route-lis-hor"));
        JsonNode r2 = nextReply();
        assertEquals("b-saga-2", r2.get("sagaId").asText(), "the duplicate must not have produced a reply");
        assertEquals("REJECTED", r2.get("result").asText());

        // compensation
        publish(RabbitMQConfig.ROUTING_KEY_SAGA_T2_COMPENSATE, command("b-saga-1", "b-evt-3", "ReleaseSlot", "route-opo-lis"));
        JsonNode r3 = nextReply();
        assertEquals("RELEASED", r3.get("result").asText());

        assertEquals(1, reservations.findAll().stream().filter(r -> r.getSagaId().equals("b-saga-1")).count());

        // WP2 metrics, one count per handled command
        assertEquals(1.0, meterRegistry.counter("aisafe.saga.t2.commands", "action", "reserve", "result", "RESERVED").count());
        assertEquals(1.0, meterRegistry.counter("aisafe.saga.t2.commands", "action", "reserve", "result", "DUPLICATE").count());
        assertEquals(1.0, meterRegistry.counter("aisafe.saga.t2.commands", "action", "reserve", "result", "REJECTED").count());
        assertEquals(1.0, meterRegistry.counter("aisafe.saga.t2.commands", "action", "release", "result", "RELEASED").count());
    }

    @Test
    void malformedCommandGoesToTheDlq() {
        publish(RabbitMQConfig.ROUTING_KEY_SAGA_T2_COMMAND, "{not json");

        Message dead = rabbitTemplate.receive(RabbitMQConfig.SAGA_T2_DLQ_NAME, 15_000);
        assertNotNull(dead);
        assertEquals("{not json", new String(dead.getBody(), StandardCharsets.UTF_8));
    }
}
