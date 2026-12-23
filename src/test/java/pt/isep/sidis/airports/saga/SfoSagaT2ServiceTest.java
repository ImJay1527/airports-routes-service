package pt.isep.sidis.airports.saga;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import pt.isep.sidis.airports.messaging.RabbitMQConfig;
import pt.isep.sidis.airports.messaging.outbox.OutboxEventRepository;
import pt.isep.sidis.airports.slots.domain.DepartureSlotReservation;
import pt.isep.sidis.airports.slots.repositories.DepartureSlotReservationRepository;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class SfoSagaT2ServiceTest {

    private static final Instant DEP = Instant.parse("2026-12-22T10:00:00Z");

    @Autowired private SfoSagaT2Service service;
    @Autowired private DepartureSlotReservationRepository reservations;
    @Autowired private ProcessedSagaCommandRepository processed;
    @Autowired private OutboxEventRepository outbox;

    @BeforeEach
    void clean() {
        reservations.deleteAll();
        processed.deleteAll();
        outbox.deleteAll();
    }

    private SfoSagaT2Command reserve(String sagaId, String routeId, String category, int minRunway) {
        return new SfoSagaT2Command(sagaId, UUID.randomUUID().toString(), "T2", "ReserveSlot", routeId, "TP100",
                DEP, DEP.plusSeconds(3600), category, minRunway);
    }

    private SfoSagaT2Reply handle(SfoSagaT2Command c) {
        return service.handle(c, c.isCompensation()).reply();
    }

    @Test
    void reservesSlotAtDepartureAirportAndRepliesThroughOutbox() {
        SfoSagaT2Reply reply = handle(reserve("saga-ok", "route-opo-lis", "CAT_C", 2100));

        assertEquals("RESERVED", reply.result());
        assertEquals("T2", reply.step());
        DepartureSlotReservation slot = reservations.findBySagaId("saga-ok").orElseThrow();
        assertEquals("OPO", slot.getAirportIata());
        assertTrue(outbox.findAll().stream().anyMatch(e ->
                e.getRoutingKey().equals(RabbitMQConfig.ROUTING_KEY_SAGA_T2_REPLY) && e.getPayload().contains("saga-ok")));
    }

    @Test
    void ruleR2RejectsShortRunway() {
        // Horta's longest runway is 1700 m, an A320neo needs 2100 m
        SfoSagaT2Reply reply = handle(reserve("saga-r2", "route-lis-hor", "CAT_C", 2100));

        assertEquals("REJECTED", reply.result());
        assertTrue(reply.reason().startsWith("R2:"), reply.reason());
        assertTrue(reservations.findBySagaId("saga-r2").isEmpty());
    }

    @Test
    void rejectsCategoryTheAirportsAreNotCertifiedFor() {
        SfoSagaT2Reply reply = handle(reserve("saga-cat", "route-opo-lis", "CAT_E", 3100));

        assertEquals("REJECTED", reply.result());
        assertTrue(reply.reason().contains("not certified for category CAT_E"), reply.reason());
    }

    @Test
    void rejectsInactiveOrUnknownRoute() {
        assertEquals("REJECTED", handle(reserve("saga-old", "route-opo-mad-old", "CAT_C", 2100)).result());
        assertEquals("REJECTED", handle(reserve("saga-none", "route-xxx", "CAT_C", 2100)).result());
    }

    @Test
    void duplicatedCommandChangesNothingButSendsTheSameReplyAgain() {
        SfoSagaT2Command command = reserve("saga-dup", "route-opo-lis", "CAT_C", 2100);
        SfoSagaT2Reply first = handle(command);
        long outboxBefore = outbox.count();

        SfoSagaT2Service.Outcome second = service.handle(command, false);

        assertTrue(second.duplicate());
        assertEquals(first, second.reply(), "the stored reply, unchanged");
        assertEquals(1, reservations.count());
        assertEquals(outboxBefore + 1, outbox.count(), "the reply goes out again");
    }

    @Test
    void compensationReleasesTheSlot() {
        handle(reserve("saga-comp", "route-opo-lis", "CAT_C", 2100));

        SfoSagaT2Command release = new SfoSagaT2Command("saga-comp", UUID.randomUUID().toString(), "T2",
                "ReleaseSlot", "route-opo-lis", "TP100", DEP, null, null, null);
        assertEquals("RELEASED", handle(release).result());

        assertEquals(DepartureSlotReservation.Status.RELEASED,
                reservations.findBySagaId("saga-comp").orElseThrow().getStatus());
    }

    @Test
    void commandArrivingAfterItsCompensationReservesNothing() {
        SfoSagaT2Command release = new SfoSagaT2Command("saga-late", UUID.randomUUID().toString(), "T2",
                "ReleaseSlot", "route-opo-lis", "TP100", DEP, null, null, null);
        assertEquals("RELEASED", handle(release).result());

        SfoSagaT2Reply late = handle(reserve("saga-late", "route-opo-lis", "CAT_C", 2100));

        assertEquals("REJECTED", late.result());
        assertEquals("Saga already compensated", late.reason());
        assertTrue(reservations.findBySagaId("saga-late").isEmpty());
    }
}
