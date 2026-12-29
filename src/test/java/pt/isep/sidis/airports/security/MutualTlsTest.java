package pt.isep.sidis.airports.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import pt.isep.sidis.airports.common.security.ServiceTokenSource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Mutual TLS on /internal/** (A3 WP4) on a real HTTPS port, with CAs and certificates made for this run (TestPki): a service
 * token is not enough, the caller must also present the certificate of Flight Operations or of another replica of this
 * service, signed by the AISafe CA. The paths users call need no certificate.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("tls")
class MutualTlsTest {

    private static final String PASSWORD = TestPki.PASSWORD;
    private static final Path CA = TestPki.create("ca", "airports", "flightops", "aircraft");
    private static final Path OTHER_CA = TestPki.create("other-ca", "flightops");

    @LocalServerPort int port;
    @Autowired ServiceTokenSource tokens;
    @Autowired SslBundles sslBundles;

    @DynamicPropertySource
    static void certificates(DynamicPropertyRegistry registry) {
        registry.add("SSL_KEYSTORE", () -> CA.resolve("airports.p12").toUri().toString());
        registry.add("SSL_TRUSTSTORE", () -> CA.resolve("truststore.p12").toUri().toString());
        registry.add("SSL_PASSWORD", () -> PASSWORD);
    }

    @Test
    void anotherReplicaPresentsItsCertificateThroughTheClientBundle() throws Exception {
        SSLContext peerClient = sslBundles.getBundle("client").createSslContext();
        assertThat(get(peerClient, "/internal/airports/LIS")).isEqualTo(200);
    }

    @Test
    void flightOperationsIsAllowed() throws Exception {
        assertThat(get(tls(CA, "flightops"), "/internal/airports/LIS")).isEqualTo(200);
    }

    @Test
    void aServiceTokenAloneIsNotEnough() throws Exception {
        assertThat(get(tls(CA, null), "/internal/airports/LIS")).isEqualTo(403);
    }

    @Test
    void theCertificateOfAServiceThatDoesNotCallUsIsNotEnough() throws Exception {
        assertThat(get(tls(CA, "aircraft"), "/internal/airports/LIS")).isEqualTo(403);
    }

    /** The server only asks for certificates of the AISafe CA, so one from another CA is never accepted as a client's. */
    @Test
    void aCertificateFromAnotherCaIsNotAccepted() throws Exception {
        assertThat(get(tls(OTHER_CA, "flightops"), "/internal/airports/LIS")).isEqualTo(403);
    }

    @Test
    void usersNeedNoCertificate() throws Exception {
        assertThat(get(tls(CA, null), "/actuator/health")).isEqualTo(200);
        assertThat(get(tls(CA, null), "/v3/api-docs")).isEqualTo(200);
    }

    /** GET with a service token over the given TLS context; returns the status code. */
    private int get(SSLContext tls, String path) throws Exception {
        try (HttpClient client = HttpClient.newBuilder().sslContext(tls).build()) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://localhost:" + port + path))
                    .header("Authorization", tokens.bearer()).GET().build();
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    /** Trusts the AISafe CA; presents the certificate of {@code service} (signed by the CA in {@code dir}) if given. */
    private static SSLContext tls(Path dir, String service) throws Exception {
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(load(CA.resolve("truststore.p12")));
        KeyManagerFactory keys = null;
        if (service != null) {
            keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(load(dir.resolve(service + ".p12")), PASSWORD.toCharArray());
        }
        SSLContext context = SSLContext.getInstance("TLSv1.3");
        context.init(keys == null ? null : keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }

    private static KeyStore load(Path file) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, PASSWORD.toCharArray());
        }
        return store;
    }
}
