package pt.isep.sidis.airports.saga;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

import java.time.Instant;

/**
 * Idempotency record: the eventId of every T2 command already handled. The broker delivers at least once,
 * so a command whose eventId is here is acknowledged without changing anything.
 */
@Getter
@Entity
@Table(name = "processed_saga_commands")
public class ProcessedSagaCommand {

    @Id
    @Column(name = "event_id")
    private String eventId;

    @Column(name = "saga_id", nullable = false)
    private String sagaId;

    @Column(nullable = false)
    private String result;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedSagaCommand() {}

    public ProcessedSagaCommand(String eventId, String sagaId, String result) {
        this.eventId = eventId;
        this.sagaId = sagaId;
        this.result = result;
        this.processedAt = Instant.now();
    }
}
