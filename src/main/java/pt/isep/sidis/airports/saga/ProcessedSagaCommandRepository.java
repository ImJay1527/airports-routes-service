package pt.isep.sidis.airports.saga;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ProcessedSagaCommandRepository extends JpaRepository<ProcessedSagaCommand, String> {

    boolean existsBySagaIdAndResult(String sagaId, String result);
}
