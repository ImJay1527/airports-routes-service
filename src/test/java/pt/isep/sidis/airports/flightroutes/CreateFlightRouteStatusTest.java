package pt.isep.sidis.airports.flightroutes;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "airports.db.name=create_route_status_db")
@AutoConfigureMockMvc
class CreateFlightRouteStatusTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @WithMockUser(roles = "ATCC")
    void creatingARouteAnswers201() throws Exception {
        mockMvc.perform(post("/api/flight-routes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"originIata":"LIS","destinationIata":"OPO","distance":277,
                                 "estimatedFlightTime":45,"minRangeRequired":350,"minCapacityRequired":100}
                                """))
                .andExpect(status().isCreated());
    }
}
