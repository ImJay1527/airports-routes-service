package pt.isep.sidis.airports.security;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A CA and certificates for some services, made in a temporary folder when a test runs (as scripts/generate-dev-certs.sh
 * makes them), so that the TLS tests need neither certs/ nor a password kept in the repository. The folder holds
 * {@code truststore.p12} (the CA certificate) and {@code <service>.p12} (key and certificate, CN=service, valid for
 * localhost, for servers and clients); every store has the password {@link #PASSWORD}.
 */
final class TestPki {

    static final String PASSWORD = UUID.randomUUID().toString();

    private TestPki() {
    }

    static Path create(String caName, String... services) {
        try {
            Path dir = Files.createTempDirectory("airports-pki");
            keytool(dir, "-genkeypair", "-alias", "ca", "-dname", "CN=" + caName, "-ext", "bc:c", "-keyalg", "EC",
                    "-keystore", "ca.p12");
            keytool(dir, "-exportcert", "-alias", "ca", "-keystore", "ca.p12", "-rfc", "-file", "ca.crt");
            keytool(dir, "-importcert", "-noprompt", "-alias", "ca", "-file", "ca.crt", "-keystore", "truststore.p12");
            for (String service : services) {
                String store = service + ".p12";
                keytool(dir, "-genkeypair", "-alias", service, "-dname", "CN=" + service + ", O=Test", "-keyalg", "EC",
                        "-keystore", store);
                keytool(dir, "-certreq", "-alias", service, "-keystore", store, "-file", service + ".csr");
                keytool(dir, "-gencert", "-alias", "ca", "-keystore", "ca.p12", "-rfc", "-infile", service + ".csr",
                        "-outfile", service + ".crt", "-ext", "SAN=dns:localhost", "-ext", "EKU=serverAuth,clientAuth");
                keytool(dir, "-importcert", "-noprompt", "-alias", "ca", "-file", "ca.crt", "-keystore", store);
                keytool(dir, "-importcert", "-noprompt", "-alias", service, "-file", service + ".crt", "-keystore", store);
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void keytool(Path dir, String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString()));
        command.addAll(List.of(arguments));
        command.addAll(List.of("-storetype", "PKCS12", "-storepass", PASSWORD));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        try {
            if (process.waitFor() != 0) {
                throw new IOException("keytool " + arguments[0] + ": " + output);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
