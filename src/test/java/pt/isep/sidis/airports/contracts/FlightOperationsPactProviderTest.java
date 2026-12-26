package pt.isep.sidis.airports.contracts;

import au.com.dius.pact.provider.junit5.HttpTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import org.apache.hc.core5.http.HttpRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import pt.isep.sidis.airports.common.security.JwtUtils;

/**
 * Provider side of the consumer-driven contract (Pact) for the HTTP calls from Flight Operations: every request in
 * src/test/resources/pacts (written by flight-operations-service) is sent to this service, on its bootstrap data.
 */
@Provider("airports-routes-service")
@PactFolder("pacts")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FlightOperationsPactProviderTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtUtils jwtUtils;

    @BeforeEach
    void target(PactVerificationContext context) {
        context.setTarget(new HttpTestTarget("localhost", port));
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void theContractIsMet(PactVerificationContext context, HttpRequest request) {
        // the token in the contract is only an example: a real service token takes its place
        request.setHeader("Authorization", "Bearer " + jwtUtils.generateServiceToken("flight-operations-service"));
        context.verifyInteraction();
    }

    @State("route route-opo-lis exists and is active")
    void activeRoute() {
        // bootstrap data
    }

    @State("route route-unknown does not exist")
    void unknownRoute() {
        // nothing to prepare
    }

    @State("airport LIS exists")
    void airport() {
        // bootstrap data
    }
}
