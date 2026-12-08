package pt.isep.sidis.airports.slots.domain;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.Instant;

/**
 * A departure slot held by one SFO Saga (step T2) at the departure airport, for one UTC hour.
 * One reservation per saga: the unique sagaId also makes a repeated T2 command harmless.
 */
@Getter
@Entity
@Table(name = "departure_slot_reservations",
        indexes = @Index(name = "idx_slot_airport_hour", columnList = "airport_iata, slot_hour"))
public class DepartureSlotReservation {

    public enum Status { RESERVED, RELEASED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "saga_id", nullable = false, unique = true)
    private String sagaId;

    @Column(name = "airport_iata", nullable = false, length = 3)
    private String airportIata;

    /** Start of the UTC hour the departure falls in (e.g. 10:42Z is held in the 10:00Z slot). */
    @Column(name = "slot_hour", nullable = false)
    private Instant slotHour;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "reserved_at", nullable = false)
    private Instant reservedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected DepartureSlotReservation() {}

    public DepartureSlotReservation(String sagaId, String airportIata, Instant slotHour) {
        this.sagaId = sagaId;
        this.airportIata = airportIata;
        this.slotHour = slotHour;
        this.status = Status.RESERVED;
        this.reservedAt = Instant.now();
    }

    /** Compensation of T2. Returns false if it was already released, so a repeated ReleaseSlot changes nothing. */
    public boolean release() {
        if (status == Status.RELEASED) {
            return false;
        }
        status = Status.RELEASED;
        releasedAt = Instant.now();
        return true;
    }
}
