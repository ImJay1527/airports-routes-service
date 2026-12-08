package pt.isep.sidis.airports.saga;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Reply of step T2 to the SFO orchestrator (routing key saga.sfo.t2.reply).
 * result: RESERVED | REJECTED | RELEASED. eventId echoes the command it answers.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SfoSagaT2Reply(
        String sagaId,
        String eventId,
        String step,
        String routeId,
        String result,
        String reason,
        Instant occurredAt
) {
}
