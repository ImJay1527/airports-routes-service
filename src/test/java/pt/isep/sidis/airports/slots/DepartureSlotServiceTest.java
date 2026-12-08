package pt.isep.sidis.airports.slots;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import pt.isep.sidis.airports.airportmanagement.domain.Airport;
import pt.isep.sidis.airports.airportmanagement.repositories.AirportRepository;
import pt.isep.sidis.airports.slots.repositories.DepartureSlotReservationRepository;
import pt.isep.sidis.airports.slots.services.DepartureSlotService;
import pt.isep.sidis.airports.slots.services.DepartureSlotService.SlotDecision;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class DepartureSlotServiceTest {

    private static final Instant DEP = Instant.parse("2026-12-22T10:15:00Z");

    @Autowired private DepartureSlotService slots;
    @Autowired private AirportRepository airports;
    @Autowired private DepartureSlotReservationRepository reservations;

    @BeforeEach
    void capacityOfTwoAtOporto() {
        reservations.deleteAll();
        Airport opo = airports.findByIataCode_Code("OPO").orElseThrow();
        opo.setDepartureSlotsPerHour(2);
        airports.save(opo);
    }

    @Test
    void rejectsWhenTheHourIsFull() {
        assertTrue(slots.reserve("saga-1", "OPO", DEP).reserved());
        assertTrue(slots.reserve("saga-2", "OPO", DEP.plusSeconds(1800)).reserved()); // 10:45, same hour

        SlotDecision third = slots.reserve("saga-3", "OPO", DEP);
        assertFalse(third.reserved());
        assertTrue(third.reason().contains("No departure slot left"));

        // the next hour is a different slot
        assertTrue(slots.reserve("saga-4", "OPO", DEP.plusSeconds(3600)).reserved());
    }

    @Test
    void repeatedCommandDoesNotTakeASecondSlot() {
        assertTrue(slots.reserve("saga-1", "OPO", DEP).reserved());
        assertTrue(slots.reserve("saga-1", "OPO", DEP).reserved());

        assertEquals(1, reservations.count());
    }

    @Test
    void releaseFreesTheSlotAndIsIdempotent() {
        slots.reserve("saga-1", "OPO", DEP);
        slots.reserve("saga-2", "OPO", DEP);

        slots.release("saga-1");
        slots.release("saga-1");          // duplicated ReleaseSlot
        slots.release("saga-unknown");    // compensation of a saga that never got a slot

        assertTrue(slots.reserve("saga-3", "OPO", DEP).reserved());
        assertFalse(slots.reserve("saga-1", "OPO", DEP).reserved(), "a released saga must not get its slot back");
    }

    @Test
    void unknownAirportIsRejected() {
        assertFalse(slots.reserve("saga-1", "XXX", DEP).reserved());
    }

    @Test
    void concurrentSagasNeverExceedCapacity() throws Exception {
        int sagas = 8;
        ExecutorService pool = Executors.newFixedThreadPool(sagas);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SlotDecision>> results = new ArrayList<>();
        for (int i = 0; i < sagas; i++) {
            String sagaId = "concurrent-" + i;
            results.add(pool.submit(() -> {
                start.await();
                return slots.reserve(sagaId, "OPO", DEP);
            }));
        }
        start.countDown();

        int reserved = 0;
        for (Future<SlotDecision> r : results) {
            if (r.get(30, TimeUnit.SECONDS).reserved()) reserved++;
        }
        pool.shutdown();

        assertEquals(2, reserved);
        assertEquals(2, reservations.count());
    }
}
