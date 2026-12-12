package pt.isep.sidis.airports.messaging.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashMap;
import java.util.Map;

/**
 * Service to enqueue domain events into the transactional outbox table.
 * Saved within the business transaction, ensuring zero phantom events on rollback.
 */
@Service
public class OutboxService {

    private static final Logger log = LoggerFactory.getLogger(OutboxService.class);
    static final String TRACEPARENT = "traceparent";

    private final OutboxEventRepository outboxRepository;
    private final OutboxDispatcher dispatcher;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    public OutboxService(OutboxEventRepository outboxRepository,
                         OutboxDispatcher dispatcher,
                         ObjectMapper objectMapper,
                         ObjectProvider<Tracer> tracer,
                         ObjectProvider<Propagator> propagator) {
        this.outboxRepository = outboxRepository;
        this.dispatcher = dispatcher;
        this.objectMapper = objectMapper;
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void enqueue(String routingKey, String eventId, String eventType, Object event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            OutboxEvent outboxEvent = new OutboxEvent(eventId, eventType, routingKey, payload, currentTraceParent());
            outboxRepository.save(outboxEvent);

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        dispatcher.wakeUp();
                    }
                });
            } else {
                dispatcher.wakeUp();
            }
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize event [{}] to JSON for outbox: {}", eventId, e.getMessage());
            throw new RuntimeException("Outbox serialization error", e);
        }
    }

    /** The dispatcher publishes from its own thread, so the current trace is stored with the row. */
    private String currentTraceParent() {
        Tracer t = tracer.getIfAvailable();
        Propagator p = propagator.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        if (span == null || p == null) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        p.inject(span.context(), headers, Map::put);
        return headers.get(TRACEPARENT);
    }
}
