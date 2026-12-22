package pt.isep.sidis.airports.messaging.dlq;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;
import pt.isep.sidis.airports.messaging.RabbitMQConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A3 WP3: inspect and reprocess the messages that ended in a dead-letter queue after the listener retries.
 * The x-death header RabbitMQ adds on dead-lettering names the queue the message came from; reprocessing
 * publishes it back to exactly that queue (default exchange), so it is not fanned out to every replica again.
 * A message is removed from the DLQ only after the broker confirms the republish.
 */
@Service
public class DeadLetterService {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterService.class);

    public static final Set<String> DEAD_LETTER_QUEUES =
            Set.of(RabbitMQConfig.DLQ_NAME, RabbitMQConfig.SAGA_T2_DLQ_NAME);

    private final RabbitTemplate rabbitTemplate;

    public DeadLetterService(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public record DeadLetter(String eventId, String eventType, String originalQueue, String originalRoutingKey,
                             String reason, long deathCount, String payload) {
    }

    /** Reads up to {@code limit} messages and puts them all back in the DLQ (nothing is consumed). */
    public List<DeadLetter> peek(String dlq, int limit) {
        return rabbitTemplate.execute(channel -> {
            List<DeadLetter> found = new ArrayList<>();
            long lastTag = -1;
            for (int i = 0; i < limit; i++) {
                GetResponse msg = channel.basicGet(dlq, false);
                if (msg == null) {
                    break;
                }
                lastTag = msg.getEnvelope().getDeliveryTag();
                found.add(describe(msg));
            }
            if (lastTag >= 0) {
                channel.basicNack(lastTag, true, true);
            }
            return found;
        });
    }

    /** Moves up to {@code limit} messages back to their original queue; returns how many were moved. */
    public int reprocess(String dlq, int limit) {
        return rabbitTemplate.execute(channel -> {
            channel.confirmSelect();
            int moved = 0;
            for (int i = 0; i < limit; i++) {
                GetResponse msg = channel.basicGet(dlq, false);
                if (msg == null) {
                    break;
                }
                if (!republish(channel, msg)) {
                    break;
                }
                moved++;
            }
            return moved;
        });
    }

    private boolean republish(Channel channel, GetResponse msg) throws IOException {
        long tag = msg.getEnvelope().getDeliveryTag();
        DeadLetter letter = describe(msg);
        if (letter.originalQueue() == null) {
            log.warn("Dead letter {} has no x-death origin; left in the DLQ", letter.eventId());
            channel.basicNack(tag, false, true);
            return false;
        }
        try {
            channel.basicPublish("", letter.originalQueue(), msg.getProps(), msg.getBody());
            channel.waitForConfirmsOrDie(5000);
        } catch (Exception e) {
            channel.basicNack(tag, false, true); // keep it in the DLQ
            throw new IOException("Republish of dead letter " + letter.eventId() + " failed", e);
        }
        channel.basicAck(tag, false);
        log.info("Reprocessed dead letter {} ({}) back to queue {}", letter.eventId(), letter.eventType(),
                letter.originalQueue());
        return true;
    }

    private static DeadLetter describe(GetResponse msg) {
        Map<String, Object> headers = msg.getProps().getHeaders() != null ? msg.getProps().getHeaders() : Map.of();
        String queue = null;
        String routingKey = null;
        String reason = null;
        long count = 0;
        if (headers.get("x-death") instanceof List<?> deaths && !deaths.isEmpty()
                && deaths.get(0) instanceof Map<?, ?> last) {
            queue = str(last.get("queue"));
            reason = str(last.get("reason"));
            count = last.get("count") instanceof Number n ? n.longValue() : 0;
            if (last.get("routing-keys") instanceof List<?> keys && !keys.isEmpty()) {
                routingKey = str(keys.get(0));
            }
        }
        return new DeadLetter(str(headers.get("eventId")), str(headers.get("eventType")), queue, routingKey,
                reason, count, new String(msg.getBody(), StandardCharsets.UTF_8));
    }

    private static String str(Object value) {
        return value != null ? value.toString() : null;
    }
}
