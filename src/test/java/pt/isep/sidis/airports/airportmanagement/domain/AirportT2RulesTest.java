package pt.isep.sidis.airports.airportmanagement.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AirportT2RulesTest {

    private Airport airport() {
        Location loc = new Location("Açores", "Portugal", "Horta", new GPSCoordinates(38.5199, -28.7159));
        return new Airport(new IATACode("HOR"), "Horta", loc, new Timezone("UTC-01:00"));
    }

    @Test
    void certificationCategoryIsCaseInsensitive() {
        Airport a = airport();
        a.addCertificationCategory("cat_c");

        assertTrue(a.isCertifiedForCategory("CAT_C"));
        assertFalse(a.isCertifiedForCategory("CAT_E"));
        assertFalse(a.isCertifiedForCategory(null));
    }

    @Test
    void longestRunwayIsUsedForRuleR2() {
        Airport a = airport();
        assertEquals(0, a.getLongestRunwayMeters());

        a.addRunway(new Runway("10/28", 1700.0, Orientation.E));
        a.addRunway(new Runway("02/20", 1200.0, Orientation.N));

        assertEquals(1700, a.getLongestRunwayMeters());
    }

    @Test
    void departureSlotsDefaultAndValidation() {
        Airport a = airport();
        assertEquals(Airport.DEFAULT_DEPARTURE_SLOTS_PER_HOUR, a.getDepartureSlotsPerHour());

        a.setDepartureSlotsPerHour(2);
        assertEquals(2, a.getDepartureSlotsPerHour());

        assertThrows(IllegalArgumentException.class, () -> a.setDepartureSlotsPerHour(0));
    }
}
