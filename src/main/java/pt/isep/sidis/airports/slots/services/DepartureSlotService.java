package pt.isep.sidis.airports.slots.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pt.isep.sidis.airports.airportmanagement.domain.Airport;
import pt.isep.sidis.airports.airportmanagement.repositories.AirportRepository;
import pt.isep.sidis.airports.slots.domain.DepartureSlotReservation;
import pt.isep.sidis.airports.slots.repositories.DepartureSlotReservationRepository;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Departure slots of SFO step T2: each airport accepts at most departureSlotsPerHour departures per UTC hour.
 */
@Service
public class DepartureSlotService {

    private static final Logger log = LoggerFactory.getLogger(DepartureSlotService.class);

    public record SlotDecision(boolean reserved, String reason) {}

    private final AirportRepository airportRepository;
    private final DepartureSlotReservationRepository reservationRepository;

    public DepartureSlotService(AirportRepository airportRepository,
                                DepartureSlotReservationRepository reservationRepository) {
        this.airportRepository = airportRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public SlotDecision reserve(String sagaId, String airportIata, Instant departure) {
        // A repeated command for the same saga returns the first outcome instead of taking a second slot.
        Optional<DepartureSlotReservation> existing = reservationRepository.findBySagaId(sagaId);
        if (existing.isPresent()) {
            return existing.get().getStatus() == DepartureSlotReservation.Status.RESERVED
                    ? new SlotDecision(true, "Slot already reserved for this saga")
                    : new SlotDecision(false, "Slot of this saga was already released");
        }

        // The row lock serialises reservations at this airport until commit, so the count below cannot go stale.
        Optional<Airport> airport = airportRepository.findByIataCodeForUpdate(airportIata);
        if (airport.isEmpty()) {
            return new SlotDecision(false, "Unknown departure airport " + airportIata);
        }

        Instant slotHour = departure.truncatedTo(ChronoUnit.HOURS);
        int capacity = airport.get().getDepartureSlotsPerHour();
        long taken = reservationRepository.countByAirportIataAndSlotHourAndStatus(
                airportIata, slotHour, DepartureSlotReservation.Status.RESERVED);

        if (taken >= capacity) {
            log.info("T2 saga {}: no departure slot left at {} for {} ({}/{})", sagaId, airportIata, slotHour, taken, capacity);
            return new SlotDecision(false, "No departure slot left at " + airportIata + " for " + slotHour
                    + " (capacity " + capacity + " per hour)");
        }

        reservationRepository.save(new DepartureSlotReservation(sagaId, airportIata, slotHour));
        log.info("T2 saga {}: departure slot reserved at {} for {} ({}/{})", sagaId, airportIata, slotHour, taken + 1, capacity);
        return new SlotDecision(true, "Departure slot reserved at " + airportIata + " for " + slotHour);
    }

    /** Compensation of T2 (ReleaseSlot). Idempotent: releasing twice, or a saga with no slot, changes nothing. */
    @Transactional
    public void release(String sagaId) {
        reservationRepository.findBySagaId(sagaId).ifPresentOrElse(
                r -> {
                    if (r.release()) {
                        log.info("T2 saga {}: departure slot released at {} for {}", sagaId, r.getAirportIata(), r.getSlotHour());
                    }
                },
                () -> log.info("T2 saga {}: nothing to release", sagaId));
    }
}
