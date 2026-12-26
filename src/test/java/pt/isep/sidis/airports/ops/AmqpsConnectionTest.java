package pt.isep.sidis.airports.ops;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * WP4: with the tls and amqps profiles the service talks to a broker that only offers AMQPS.
 * The broker, set up like the group's one (TLS 1.3 only, no plain listener), uses a throwaway self-signed certificate for
 * localhost, generated when the test runs (no key in the repository); the client bundle of the tls profile is pointed at
 * a truststore holding it.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles({"tls", "amqps"})
class AmqpsConnectionTest {

    private static final TestBrokerCertificate CERTS = TestBrokerCertificate.generate();

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-management")
            .withCopyFileToContainer(MountableFile.forHostPath(CERTS.key, 0644), "/etc/rabbitmq/certs/broker.key")
            .withCopyFileToContainer(MountableFile.forHostPath(CERTS.certificate, 0644),
                    "/etc/rabbitmq/certs/broker.crt")
            .withRabbitMQConfigSysctl(MountableFile.forClasspathResource("amqps/rabbitmq.conf"));

    @DynamicPropertySource
    static void amqps(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpsPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        // the tls profile's stores: the client trusts the broker's certificate; the keystores (server, and client for
        // mutual TLS) only need to exist, so they reuse the broker's key
        registry.add("SSL_TRUSTSTORE", () -> CERTS.truststore.toUri().toString());
        registry.add("SSL_KEYSTORE", () -> CERTS.keystore.toUri().toString());
        registry.add("SSL_PASSWORD", () -> TestBrokerCertificate.PASSWORD);
        registry.add("spring.ssl.bundle.jks.server.key.alias", () -> "broker");
        registry.add("spring.ssl.bundle.jks.client.key.alias", () -> "broker");
    }

    @Autowired private RabbitTemplate rabbitTemplate;
    @Autowired private RabbitAdmin rabbitAdmin;

    @Test
    void sendsAndReceivesOverAmqps() {
        rabbitAdmin.declareQueue(new Queue("test.amqps", false));

        rabbitTemplate.send("", "test.amqps", MessageBuilder.withBody("over TLS".getBytes(StandardCharsets.UTF_8)).build());

        Message m = rabbitTemplate.receive("test.amqps", 10_000);
        assertNotNull(m, "no message: the TLS connection to the broker failed");
        assertEquals("over TLS", new String(m.getBody(), StandardCharsets.UTF_8));
    }
}
