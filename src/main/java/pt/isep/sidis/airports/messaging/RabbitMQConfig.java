package pt.isep.sidis.airports.messaging;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String EXCHANGE_NAME = "aisafe.events";
    public static final String DLX_NAME = "aisafe.dlx";
    public static final String DLQ_NAME = "airports.events.dlq";

    public static final String ROUTING_KEY_AIRPORT_CREATED = "airport.created";
    public static final String ROUTING_KEY_AIRPORT_STATUS = "airport.status.changed";
    public static final String ROUTING_KEY_AIRPORT_CERTIFICATION = "airport.certification.added";
    public static final String ROUTING_KEY_ROUTE_CREATED = "route.created";
    public static final String ROUTING_KEY_ROUTE_UPDATED = "route.updated";
    public static final String ROUTING_KEY_ROUTE_DEACTIVATED = "route.deactivated";

    // A3, SFO Saga step T2 (same naming as step T3 in aircraft-maintenance-service)
    public static final String SAGA_T2_COMMAND_QUEUE = "saga.sfo.t2.commands";
    public static final String SAGA_T2_DLQ_NAME = "saga.sfo.t2.dlq";
    public static final String ROUTING_KEY_SAGA_T2_COMMAND = "saga.sfo.t2.command";
    public static final String ROUTING_KEY_SAGA_T2_COMPENSATE = "saga.sfo.t2.compensate";
    public static final String ROUTING_KEY_SAGA_T2_REPLY = "saga.sfo.t2.reply";

    @Bean
    public TopicExchange aisafeExchange(@Value("${aisafe.rabbitmq.exchange:${sidis.rabbitmq.exchange:" + EXCHANGE_NAME + "}}") String exchangeName) {
        return new TopicExchange(exchangeName, true, false);
    }

    @Bean
    public TopicExchange deadLetterExchange() {
        return new TopicExchange(DLX_NAME, true, false);
    }

    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(DLQ_NAME).build();
    }

    @Bean
    public Binding deadLetterBinding(Queue deadLetterQueue, TopicExchange deadLetterExchange) {
        return BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(DLQ_NAME);
    }

    /**
     * Dedicated queue per replica instance (Publish/Subscribe pattern).
     * Configured with DLX, DLQ routing, message TTL, and max-length to fulfill Point 5.
     * In k3s the instance name is the pod name, which changes on every restart: with expires-ms set, RabbitMQ
     * deletes the queue of a pod that is gone after that long without a consumer (off by default).
     */
    @Bean
    public Queue replicaQueue(@Value("${airports.instance-name:instance1}") String instanceName,
                              @Value("${airports.replica-queue.expires-ms:0}") long expiresMs) {
        QueueBuilder builder = QueueBuilder.durable("airports.events." + instanceName)
                .withArgument("x-dead-letter-exchange", DLX_NAME)
                .withArgument("x-dead-letter-routing-key", DLQ_NAME)
                .withArgument("x-max-length", 1000)
                .withArgument("x-message-ttl", 86400000);
        if (expiresMs > 0) {
            builder.withArgument("x-expires", expiresMs);
        }
        return builder.build();
    }

    @Bean
    public Binding bindingAirportEvents(Queue replicaQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(replicaQueue).to(aisafeExchange).with("airport.#");
    }

    @Bean
    public Binding bindingRouteEvents(Queue replicaQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(replicaQueue).to(aisafeExchange).with("route.#");
    }

    @Bean
    public Binding bindingAircraftEvents(Queue replicaQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(replicaQueue).to(aisafeExchange).with("aircraft.#");
    }

    /**
     * One queue shared by all replicas (competing consumers), unlike the per-replica event queues:
     * each T2 command must be handled once. Failed commands go to saga.sfo.t2.dlq.
     */
    @Bean
    public Queue sagaT2CommandQueue() {
        return QueueBuilder.durable(SAGA_T2_COMMAND_QUEUE)
                .withArgument("x-dead-letter-exchange", DLX_NAME)
                .withArgument("x-dead-letter-routing-key", SAGA_T2_DLQ_NAME)
                .build();
    }

    @Bean
    public Queue sagaT2DeadLetterQueue() {
        return QueueBuilder.durable(SAGA_T2_DLQ_NAME).build();
    }

    @Bean
    public Binding sagaT2DeadLetterBinding(Queue sagaT2DeadLetterQueue, TopicExchange deadLetterExchange) {
        return BindingBuilder.bind(sagaT2DeadLetterQueue).to(deadLetterExchange).with(SAGA_T2_DLQ_NAME);
    }

    @Bean
    public Binding sagaT2CommandBinding(Queue sagaT2CommandQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(sagaT2CommandQueue).to(aisafeExchange).with(ROUTING_KEY_SAGA_T2_COMMAND);
    }

    @Bean
    public Binding sagaT2CompensateBinding(Queue sagaT2CommandQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(sagaT2CommandQueue).to(aisafeExchange).with(ROUTING_KEY_SAGA_T2_COMPENSATE);
    }

    @Bean
    public org.springframework.amqp.rabbit.core.RabbitAdmin rabbitAdmin(ConnectionFactory connectionFactory) {
        org.springframework.amqp.rabbit.core.RabbitAdmin admin = new org.springframework.amqp.rabbit.core.RabbitAdmin(connectionFactory);
        admin.setAutoStartup(true);
        return admin;
    }

    @Bean
    public org.springframework.boot.ApplicationRunner unbindLegacyBindings(
            org.springframework.amqp.rabbit.core.RabbitAdmin rabbitAdmin,
            Queue replicaQueue,
            TopicExchange aisafeExchange) {
        return args -> {
            try {
                // Ensure legacy flight.# binding from Assignment 1 is removed from the broker queue
                rabbitAdmin.removeBinding(BindingBuilder.bind(replicaQueue).to(aisafeExchange).with("flight.#"));
            } catch (Exception ignored) {
            }
        };
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return new Jackson2JsonMessageConverter(mapper);
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory, MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        return template;
    }
}
