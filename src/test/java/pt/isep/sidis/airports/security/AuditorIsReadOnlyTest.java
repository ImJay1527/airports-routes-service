package pt.isep.sidis.airports.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WP4 access-control matrix: on the public API (/api/**), the AUDITOR role may call every read endpoint (GET) and
 * no write endpoint. Checked on every mapped endpoint, so a new endpoint cannot break the rule unnoticed.
 */
@SpringBootTest(properties = "airports.db.name=auditor_matrix_db")
class AuditorIsReadOnlyTest {

    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping mappings;

    @Test
    void auditorOnEveryReadAndOnNoWrite() {
        List<String> wrong = new ArrayList<>();
        int checked = 0;
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            PreAuthorize rule = e.getValue().getMethodAnnotation(PreAuthorize.class);
            Set<String> paths = e.getKey().getPatternValues();
            if (rule == null || paths.stream().noneMatch(p -> p.startsWith("/api/"))
                    || paths.stream().anyMatch(p -> p.startsWith("/api/admin/"))) {
                continue;
            }
            checked++;
            Set<RequestMethod> methods = e.getKey().getMethodsCondition().getMethods();
            boolean read = methods.equals(Set.of(RequestMethod.GET));
            boolean auditor = rule.value().contains("'AUDITOR'");
            if (read != auditor) {
                wrong.add(methods + " " + paths + " -> " + rule.value());
            }
        }
        assertThat(checked).isGreaterThan(15);
        assertThat(wrong).isEmpty();
    }
}
