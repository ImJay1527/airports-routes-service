package pt.isep.sidis.airports.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.util.Set;

/**
 * Mutual TLS on /internal/** (A3 WP4): besides the service token, the caller must present a certificate signed by the
 * AISafe CA (checked by the TLS layer) and issued to a service allowed to call these endpoints: Flight Operations and
 * the other replicas of this service. A stolen service token is not enough. The other paths ask for no certificate,
 * because users and Prometheus have none.
 */
@Component
@ConditionalOnProperty(name = "sidis.mtls.enforce-internal", havingValue = "true")
class InternalMtlsFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InternalMtlsFilter.class);
    private static final RequestMatcher INTERNAL = new AntPathRequestMatcher("/internal/**");
    private static final String CERTIFICATES = "jakarta.servlet.request.X509Certificate";

    private final Set<String> allowedClients;

    InternalMtlsFilter(@Value("${sidis.mtls.allowed-clients}") Set<String> allowedClients) {
        this.allowedClients = allowedClients;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !INTERNAL.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        X509Certificate[] certificates = (X509Certificate[]) request.getAttribute(CERTIFICATES);
        String client = certificates == null || certificates.length == 0 ? null : commonName(certificates[0]);
        if (client == null || !allowedClients.contains(client)) {
            log.warn("{} {} refused: client certificate {}", request.getMethod(), request.getRequestURI(),
                    client == null ? "missing" : "of " + client);
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "A client certificate of an allowed service is required");
            return;
        }
        chain.doFilter(request, response);
    }

    private static String commonName(X509Certificate certificate) {
        try {
            return new LdapName(certificate.getSubjectX500Principal().getName()).getRdns().stream()
                    .filter(rdn -> "CN".equalsIgnoreCase(rdn.getType()))
                    .map(rdn -> rdn.getValue().toString()).findFirst().orElse(null);
        } catch (InvalidNameException e) {
            return null;
        }
    }
}
