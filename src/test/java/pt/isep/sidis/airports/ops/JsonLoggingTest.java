package pt.isep.sidis.airports.ops;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WP2: with the json-logs profile every line is a JSON object carrying the MDC correlation ids.
 * Logback is configured once per JVM, so the test re-initialises it with the profile and restores it after.
 */
@ExtendWith(OutputCaptureExtension.class)
class JsonLoggingTest {

    private static final Logger log = LoggerFactory.getLogger(JsonLoggingTest.class);

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    private void initLogging(MockEnvironment env) {
        loggingSystem.cleanUp();
        loggingSystem.beforeInitialize();
        loggingSystem.initialize(new LoggingInitializationContext(env), null, null);
    }

    @AfterEach
    void restoreDefaultLogging() {
        initLogging(new MockEnvironment());
    }

    @Test
    void logLineIsJsonWithSagaIdServiceAndInstance(CapturedOutput output) {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.application.name", "airports-routes-service")
                .withProperty("airports.instance-name", "instance2");
        env.setActiveProfiles("json-logs");
        initLogging(env);

        MDC.put("sagaId", "saga-json-1");
        try {
            log.info("json logging check");
        } finally {
            MDC.remove("sagaId");
        }

        String line = output.getOut().lines()
                .filter(l -> l.contains("json logging check"))
                .findFirst().orElseThrow();
        assertThat(line).startsWith("{")
                .contains("\"sagaId\":\"saga-json-1\"")
                .contains("\"service\":\"airports-routes-service\"")
                .contains("\"instance\":\"instance2\"");
    }

    @Test
    void traceIdAndSagaIdAreInEveryEntryEvenWhenEmpty(CapturedOutput output) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("json-logs");
        initLogging(env);

        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        try {
            log.info("traced entry");
        } finally {
            MDC.remove("traceId");
        }
        log.info("entry outside any trace or saga");

        String traced = output.getOut().lines().filter(l -> l.contains("traced entry")).findFirst().orElseThrow();
        String bare = output.getOut().lines().filter(l -> l.contains("outside any trace")).findFirst().orElseThrow();
        assertThat(traced).contains("\"traceId\":\"4bf92f3577b34da6a3ce929d0e0e4736\"").contains("\"sagaId\":\"\"");
        assertThat(bare).contains("\"traceId\":\"\"").contains("\"sagaId\":\"\"");
        assertThat(traced.split("\"traceId\"", -1)).hasSize(2); // written once, not also by the MDC provider
    }
}
