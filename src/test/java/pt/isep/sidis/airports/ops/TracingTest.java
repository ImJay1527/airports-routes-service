package pt.isep.sidis.airports.ops;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** WP2: OpenTelemetry tracing is active and puts the trace ids in the MDC used by the JSON logs. */
@SpringBootTest
@AutoConfigureObservability // Spring Boot turns tracing off in tests unless asked
class TracingTest {

    @Autowired private Tracer tracer;
    @Autowired private Propagator propagator;

    @Test
    void spanInScopePutsTraceIdInMdc() {
        Span span = tracer.nextSpan().name("tracing-check").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            assertThat(MDC.get("traceId")).isEqualTo(span.context().traceId()).hasSize(32);
            assertThat(MDC.get("spanId")).isEqualTo(span.context().spanId());
        } finally {
            span.end();
        }
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    void propagatorWritesW3cTraceparent() {
        Span span = tracer.nextSpan().name("propagation-check").start();
        try {
            Map<String, String> headers = new HashMap<>();
            propagator.inject(span.context(), headers, Map::put);
            assertThat(headers.get("traceparent"))
                    .isEqualTo("00-" + span.context().traceId() + "-" + span.context().spanId() + "-01");
        } finally {
            span.end();
        }
    }
}
