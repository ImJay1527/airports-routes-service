package pt.isep.sidis.airports.airportmanagement.repositories;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import pt.isep.sidis.airports.airportmanagement.domain.Airport;

import java.util.Optional;
import java.util.List;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

@Repository
public interface AirportRepository extends JpaRepository<Airport, Long> {

    Optional<Airport> findByIataCode_Code(String code);

    /**
     * Same as findByIataCode_Code, but locks the airport row (SELECT ... FOR UPDATE) until the transaction ends.
     * Used by T2 so that two sagas, on any replica, cannot both take the last departure slot.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Airport a WHERE a.iataCode.code = :code")
    Optional<Airport> findByIataCodeForUpdate(@Param("code") String code);

    @Query("SELECT a FROM Airport a WHERE " +
           "(:city IS NULL OR a.location.city = :city) AND " +
           "(:country IS NULL OR a.location.country = :country) AND " +
           "(:name IS NULL OR a.name = :name)")
    List<Airport> searchAirports(@Param("city") String city, @Param("country") String country, @Param("name") String name);
}