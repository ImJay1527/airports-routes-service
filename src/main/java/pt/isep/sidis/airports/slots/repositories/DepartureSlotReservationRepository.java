package pt.isep.sidis.airports.slots.repositories;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import pt.isep.sidis.airports.slots.domain.DepartureSlotReservation;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface DepartureSlotReservationRepository extends JpaRepository<DepartureSlotReservation, Long> {

    Optional<DepartureSlotReservation> findBySagaId(String sagaId);

    long countByAirportIataAndSlotHourAndStatus(String airportIata, Instant slotHour,
                                                DepartureSlotReservation.Status status);
}
