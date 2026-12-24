package pt.isep.sidis.airports.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import pt.isep.sidis.airports.messaging.outbox.OutboxEvent;
import pt.isep.sidis.airports.messaging.outbox.OutboxEventRepository;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two replicas share one PostgreSQL in k3s. While one replica's outbox dispatcher holds a batch of pending events
 * (inside its transaction, until the sends are confirmed and the rows deleted), the other one must not get those
 * events, so an event is not published twice at the same time.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "aisafe.outbox.interval-ms=3600000") // the background dispatcher stays out of the way
@ActiveProfiles("postgres")
class OutboxSkipLockedPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private OutboxEventRepository outbox;
    @Autowired private TransactionTemplate transactions;

    @Test
    void eventsLockedByOneReplicaAreSkippedByTheOther() throws Exception {
        outbox.deleteAll();
        for (int i = 0; i < 3; i++) {
            outbox.save(new OutboxEvent("evt-" + i, "RouteCreated", "route.created", "{}", null));
        }

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Integer> firstReplica = CompletableFuture.supplyAsync(() -> transactions.execute(tx -> {
            List<OutboxEvent> batch = outbox.lockNextPending();
            locked.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return batch.size();
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

        List<OutboxEvent> secondReplica = transactions.execute(tx -> outbox.lockNextPending());
        release.countDown();

        assertThat(firstReplica.get(10, TimeUnit.SECONDS)).isEqualTo(3);
        assertThat(secondReplica).isEmpty();
        // the first transaction ended without deleting them: the events are available again
        List<OutboxEvent> afterwards = transactions.execute(tx -> outbox.lockNextPending());
        assertThat(afterwards).hasSize(3);
    }
}
