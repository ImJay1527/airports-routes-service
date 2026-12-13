package pt.isep.sidis.airports.saga;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

import java.time.Instant;

/**
 * Idempotency record: every T2 command already handled, with the reply it got. The broker delivers at least once,
 * so a command whose eventId is here changes nothing; its reply is sent again, because the orchestrator resends a
 * command when the first reply was lost.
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

    @Column(name = "route_id")
    private String routeId;

    @Column(nullable = false)
    private String result;

    @Column(length = 500)
    private String reason;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedSagaCommand() {}

    public ProcessedSagaCommand(String eventId, String sagaId, String routeId, String result, String reason,
                                Instant processedAt) {
        this.eventId = eventId;
        this.sagaId = sagaId;
        this.routeId = routeId;
        this.result = result;
        this.reason = reason;
        this.processedAt = processedAt;
    }
}
