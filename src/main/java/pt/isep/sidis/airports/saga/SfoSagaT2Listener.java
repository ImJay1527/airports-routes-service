package pt.isep.sidis.airports.saga;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import pt.isep.sidis.airports.messaging.RabbitMQConfig;

import java.io.IOException;

/**
 * Consumes SFO step T2 commands from the queue shared by all replicas (competing consumers),
 * so each command is handled by one replica only.
 */
@Component
public class SfoSagaT2Listener {

    private static final Logger log = LoggerFactory.getLogger(SfoSagaT2Listener.class);

    private final SfoSagaT2Service service;
    private final ObjectMapper objectMapper;

    public SfoSagaT2Listener(SfoSagaT2Service service, ObjectMapper objectMapper) {
        this.service = service;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitMQConfig.SAGA_T2_COMMAND_QUEUE)
    public void onCommand(Message message,
                          @Header(name = AmqpHeaders.RECEIVED_ROUTING_KEY, required = false) String routingKey) {
        SfoSagaT2Command command;
        try {
            command = objectMapper.readValue(message.getBody(), SfoSagaT2Command.class);
        } catch (IOException e) {
            // A malformed message will never succeed: straight to the DLQ, no retries
            throw new AmqpRejectAndDontRequeueException("Malformed T2 command: " + e.getMessage(), e);
        }
        if (isBlank(command.sagaId()) || isBlank(command.eventId())) {
            throw new AmqpRejectAndDontRequeueException("T2 command without sagaId or eventId");
        }

        boolean compensation = command.isCompensation()
                || RabbitMQConfig.ROUTING_KEY_SAGA_T2_COMPENSATE.equals(routingKey);

        MDC.put("sagaId", command.sagaId());
        try {
            // Other exceptions (e.g. database down) propagate: Spring retries, then the DLQ
            service.handle(command, compensation);
        } finally {
            MDC.remove("sagaId");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
