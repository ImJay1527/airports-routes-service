package pt.isep.sidis.airports.ops;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.UUID;

/**
 * A throwaway self-signed certificate for a test broker on localhost, generated when the test runs, so that no
 * private key is kept in the repository. Produces the PEM key and certificate RabbitMQ reads, and a PKCS12
 * truststore with the certificate for the client.
 */
final class TestBrokerCertificate {

    static final String PASSWORD = UUID.randomUUID().toString();

    final Path key;
    final Path certificate;
    final Path truststore;
    /** The same key and certificate as a PKCS12 keystore (alias {@code broker}). */
    final Path keystore;

    private TestBrokerCertificate(Path dir) {
        this.key = dir.resolve("broker.key");
        this.certificate = dir.resolve("broker.crt");
        this.truststore = dir.resolve("truststore.p12");
        this.keystore = dir.resolve("broker.p12");
    }

    static TestBrokerCertificate generate() {
        try {
            Path dir = Files.createTempDirectory("amqps-test-");
            TestBrokerCertificate certs = new TestBrokerCertificate(dir);
            Path keystore = certs.keystore;
            keytool("-genkeypair", "-alias", "broker", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                    "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                    "-keystore", keystore.toString(), "-storetype", "PKCS12", "-storepass", PASSWORD);

            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(keystore)) {
                ks.load(in, PASSWORD.toCharArray());
            }
            Key privateKey = ks.getKey("broker", PASSWORD.toCharArray());
            Certificate cert = ks.getCertificate("broker");
            Files.writeString(certs.key, pem("PRIVATE KEY", privateKey.getEncoded()), StandardCharsets.US_ASCII);
            Files.writeString(certs.certificate, pem("CERTIFICATE", cert.getEncoded()), StandardCharsets.US_ASCII);

            KeyStore trust = KeyStore.getInstance("PKCS12");
            trust.load(null, null);
            trust.setCertificateEntry("broker", cert);
            try (OutputStream out = Files.newOutputStream(certs.truststore)) {
                trust.store(out, PASSWORD.toCharArray());
            }
            return certs;
        } catch (Exception e) {
            throw new IllegalStateException("Could not generate the test broker certificate", e);
        }
    }

    private static void keytool(String... args) throws IOException, InterruptedException {
        String[] command = new String[args.length + 1];
        command[0] = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        System.arraycopy(args, 0, command, 1, args.length);
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IOException("keytool failed: " + output);
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }
}
