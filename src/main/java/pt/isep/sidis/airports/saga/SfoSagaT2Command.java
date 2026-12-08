package pt.isep.sidis.airports.saga;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * Command sent by the SFO orchestrator (flight-operations-service) for step T2.
 * action ReserveSlot (routing key saga.sfo.t2.command) or ReleaseSlot (saga.sfo.t2.compensate).
 * Same shape as the T3 command of aircraft-maintenance-service.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SfoSagaT2Command(
        String sagaId,
        String eventId,
        String step,
        @JsonAlias({"commandType", "type"})
        String action,
        String routeId,
        String flightNumber,
        @JsonAlias({"departureTime", "scheduledDeparture"})
        Instant departure,
        @JsonAlias({"arrivalTime", "scheduledArrival"})
        Instant arrival,
        // data of the aircraft model, sent by the orchestrator so T2 needs no HTTP call mid-saga
        String certificationCategory,
        Integer minRunwayLengthMeters
) {
    public boolean isCompensation() {
        return "ReleaseSlot".equalsIgnoreCase(action);
    }
}
