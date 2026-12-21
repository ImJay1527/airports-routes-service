package pt.isep.sidis.airports.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import pt.isep.sidis.airports.common.security.JwtUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Keycloak-style RS256 tokens, signed by a key published on a local JWK set endpoint. */
@SpringBootTest(properties = "airports.db.name=keycloak_rs_db")
@AutoConfigureMockMvc
@ActiveProfiles("oauth2")
class KeycloakResourceServerTest {

    private static final String ISSUER = "http://keycloak.test/realms/aisafe";
    private static final RSAKey KEY;
    private static final HttpServer JWKS;

    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            JWKS.createContext("/certs", ex -> {
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
                ex.close();
            });
            JWKS.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void keycloak(DynamicPropertyRegistry r) {
        r.add("sidis.oauth2.jwk-set-uri", () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/certs");
        r.add("sidis.oauth2.issuer-uri", () -> ISSUER);
    }

    @AfterAll
    static void stop() {
        JWKS.stop(0);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtUtils legacyJwt;

    private static String token(String issuer, String audience, String role, Instant expiresAt) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject("service-account-flight-operations-service")
                .claim("realm_access", Map.of("roles", List.of(role)))
                .expirationTime(Date.from(expiresAt))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static String valid(String role) throws Exception {
        return token(ISSUER, "aisafe-services", role, Instant.now().plusSeconds(300));
    }

    @Test
    void serviceTokenFromKeycloakIsAccepted() throws Exception {
        mockMvc.perform(get("/internal/airports/LIS").header("Authorization", "Bearer " + valid("SERVICE")))
                .andExpect(status().isOk());
    }

    @Test
    void validTokenWithoutTheRoleIsForbidden() throws Exception {
        mockMvc.perform(get("/internal/airports/LIS").header("Authorization", "Bearer " + valid("AUDITOR")))
                .andExpect(status().isForbidden());
    }

    @Test
    void wrongAudienceIsRejected() throws Exception {
        String t = token(ISSUER, "some-other-api", "SERVICE", Instant.now().plusSeconds(300));
        mockMvc.perform(get("/internal/airports/LIS").header("Authorization", "Bearer " + t))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongIssuerIsRejected() throws Exception {
        String t = token("http://evil.test/realms/aisafe", "aisafe-services", "SERVICE", Instant.now().plusSeconds(300));
        mockMvc.perform(get("/internal/airports/LIS").header("Authorization", "Bearer " + t))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        String t = token(ISSUER, "aisafe-services", "SERVICE", Instant.now().minusSeconds(600));
        mockMvc.perform(get("/internal/airports/LIS").header("Authorization", "Bearer " + t))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void assignment2SharedSecretTokenIsNoLongerAccepted() throws Exception {
        String a2 = legacyJwt.generateServiceToken("flight-operations-service");
        mockMvc.perform(get("/internal/airports/LIS").header("Authorization", "Bearer " + a2))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingTokenIsUnauthorized() throws Exception {
        mockMvc.perform(get("/internal/airports/LIS")).andExpect(status().isUnauthorized());
    }
}
