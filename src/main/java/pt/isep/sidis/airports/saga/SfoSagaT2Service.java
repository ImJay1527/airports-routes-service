package pt.isep.sidis.airports.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.airports.airportmanagement.domain.Airport;
import pt.isep.sidis.airports.airportmanagement.domain.Status;
import pt.isep.sidis.airports.flightroutes.domain.FlightRoute;
import pt.isep.sidis.airports.flightroutes.domain.RouteStatus;
import pt.isep.sidis.airports.flightroutes.repositories.FlightRouteRepository;
import pt.isep.sidis.airports.messaging.RabbitMQConfig;
import pt.isep.sidis.airports.messaging.outbox.OutboxService;
import pt.isep.sidis.airports.slots.services.DepartureSlotService;
import pt.isep.sidis.airports.slots.services.DepartureSlotService.SlotDecision;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Step T2 of the SFO Saga: validate the route and its airports, enforce rule R2 and reserve a departure slot.
 * T2 is a compensable transaction; its compensation (ReleaseSlot) frees the slot.
 *
 * Everything happens in one local transaction: the slot, the idempotency record and the reply (written to the
 * outbox) are committed together, so a crash never leaves a slot reserved without a reply, or the other way round.
 */
@Service
public class SfoSagaT2Service {

    private static final Logger log = LoggerFactory.getLogger(SfoSagaT2Service.class);
    static final String STEP = "T2";

    private final FlightRouteRepository routeRepository;
    private final DepartureSlotService slotService;
    private final ProcessedSagaCommandRepository processedRepository;
    private final OutboxService outboxService;

    public SfoSagaT2Service(FlightRouteRepository routeRepository,
                            DepartureSlotService slotService,
                            ProcessedSagaCommandRepository processedRepository,
                            OutboxService outboxService) {
        this.routeRepository = routeRepository;
        this.slotService = slotService;
        this.processedRepository = processedRepository;
        this.outboxService = outboxService;
    }

    /** The reply sent, and whether the command was a duplicate (nothing changed, the stored reply went again). */
    public record Outcome(SfoSagaT2Reply reply, boolean duplicate) {}

    @Transactional
    public Outcome handle(SfoSagaT2Command command, boolean compensation) {
        Optional<ProcessedSagaCommand> done = processedRepository.findById(command.eventId());
        if (done.isPresent()) {
            ProcessedSagaCommand p = done.get();
            SfoSagaT2Reply again = new SfoSagaT2Reply(p.getSagaId(), p.getEventId(), STEP,
                    p.getRouteId(), p.getResult(), p.getReason(), p.getProcessedAt());
            enqueueReply(again);
            log.info("T2 saga {}: duplicate command {}, reply {} sent again", command.sagaId(), command.eventId(),
                    p.getResult());
            return new Outcome(again, true);
        }

        String result;
        String reason;
        if (compensation) {
            slotService.release(command.sagaId());
            result = "RELEASED";
            reason = "Departure slot released";
        } else {
            Optional<FlightRoute> route = command.routeId() == null
                    ? Optional.empty() : routeRepository.findById(command.routeId());
            String rejection = validate(command, route);
            // A compensation that overtook its command (or a command reprocessed from the DLQ after the saga was
            // compensated) must not reserve a slot: nothing would ever release it.
            if (rejection == null && processedRepository.existsBySagaIdAndResult(command.sagaId(), "RELEASED")) {
                rejection = "Saga already compensated";
            }
            if (rejection != null) {
                result = "REJECTED";
                reason = rejection;
            } else {
                SlotDecision slot = slotService.reserve(command.sagaId(),
                        route.get().getOrigin().getIataCode().getCode(), command.departure());
                result = slot.reserved() ? "RESERVED" : "REJECTED";
                reason = slot.reason();
            }
        }

        // microseconds, as the database keeps them, so a reply sent again is identical to the first
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        processedRepository.save(new ProcessedSagaCommand(command.eventId(), command.sagaId(), command.routeId(),
                result, reason, now));
        SfoSagaT2Reply reply = new SfoSagaT2Reply(command.sagaId(), command.eventId(), STEP,
                command.routeId(), result, reason, now);
        enqueueReply(reply);

        log.info("T2 saga {}: {} ({})", command.sagaId(), result, reason);
        return new Outcome(reply, false);
    }

    private void enqueueReply(SfoSagaT2Reply reply) {
        outboxService.enqueue(RabbitMQConfig.ROUTING_KEY_SAGA_T2_REPLY, reply.eventId(), "SfoSagaT2Reply", reply);
    }

    /** Business checks of T2. Returns the reason of the rejection, or null if the saga may take a slot. */
    private String validate(SfoSagaT2Command c, Optional<FlightRoute> found) {
        if (c.departure() == null) {
            return "Missing departure time";
        }
        if (found.isEmpty()) {
            return "Unknown route " + c.routeId();
        }
        FlightRoute route = found.get();
        if (route.getRouteStatus() != RouteStatus.ACTIVE) {
            return "Route " + c.routeId() + " is not active";
        }

        for (Airport airport : new Airport[]{route.getOrigin(), route.getDestination()}) {
            String iata = airport.getIataCode().getCode();
            if (airport.getStatus() != Status.OPERATIONAL) {
                return "Airport " + iata + " is " + airport.getStatus();
            }
            if (!airport.isCertifiedForCategory(c.certificationCategory())) {
                return "Airport " + iata + " is not certified for category " + c.certificationCategory();
            }
            // Rule R2 (group 8): the longest runway of each airport must fit the aircraft model
            if (c.minRunwayLengthMeters() == null) {
                return "Missing minRunwayLengthMeters of the aircraft model";
            }
            if (airport.getLongestRunwayMeters() < c.minRunwayLengthMeters()) {
                return "R2: longest runway at " + iata + " is " + (int) airport.getLongestRunwayMeters()
                        + " m, the aircraft model needs " + c.minRunwayLengthMeters() + " m";
            }
        }
        return null;
    }
}
