package pt.isep.sidis.airports.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import pt.isep.sidis.airports.airportmanagement.repositories.AirportRepository;
import pt.isep.sidis.airports.flightroutes.domain.RouteId;
import pt.isep.sidis.airports.flightroutes.repositories.FlightRouteRepository;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * k3s mode: the instance name is a pod name (random suffix) and all replicas share one database. The whole
 * catalog is seeded regardless of the name, and the pod's event queue expires once the pod is gone.
 */
@SpringBootTest(properties = {
        "airports.db.name=shared_db_mode_db",
        "airports.instance-name=airports-routes-service-7f9c-xkqzt",
        "airports.seed.all-partitions=true",
        "airports.replica-queue.expires-ms=600000"})
class SharedDatabaseModeTest {

    @Autowired private AirportRepository airports;
    @Autowired private FlightRouteRepository routes;
    @Autowired @Qualifier("replicaQueue") private Queue replicaQueue;

    @Test
    void wholeCatalogIsSeededWhateverThePodName() {
        assertThat(airports.findByIataCode_Code("BCN")).isPresent();
        assertThat(airports.findByIataCode_Code("FAO")).isPresent();
        assertThat(routes.existsById(new RouteId("route-opo-bcn"))).isTrue();
        assertThat(routes.existsById(new RouteId("route-fao-lis"))).isTrue();
    }

    @Test
    void podEventQueueExpiresWhenThePodIsGone() {
        assertThat(replicaQueue.getName()).isEqualTo("airports.events.airports-routes-service-7f9c-xkqzt");
        assertThat(replicaQueue.getArguments()).containsEntry("x-expires", 600000L);
    }
}
