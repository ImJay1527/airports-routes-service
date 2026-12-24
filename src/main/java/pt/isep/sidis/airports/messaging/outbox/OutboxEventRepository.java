package pt.isep.sidis.airports.messaging.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {
    /**
     * The next pending events, locked until the calling transaction ends. Rows another replica has already locked
     * are skipped, so two replicas sharing the database never send the same event at the same time.
     */
    @Query(value = "SELECT * FROM outbox_events WHERE status = 'PENDING' ORDER BY id "
            + "FETCH FIRST 50 ROWS ONLY FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<OutboxEvent> lockNextPending();
}
