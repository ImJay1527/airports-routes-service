package pt.isep.sidis.airports.common.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import pt.isep.sidis.airports.cluster.ClusterConfig;

import java.time.Instant;
import java.util.Map;

/**
 * Token this service sends on its own internal calls. With the oauth2 profile it is obtained from Keycloak with the
 * Client Credentials grant (and reused until shortly before it expires); without it, the A2 shared-secret token.
 */
@Component
public class ServiceTokenSource {

    private final boolean oauth2;
    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private final JwtUtils jwtUtils;
    private final ClusterConfig clusterConfig;
    private final RestClient restClient = RestClient.create();

    private String cachedToken;
    private Instant cachedUntil = Instant.EPOCH;

    public ServiceTokenSource(@Value("${sidis.oauth2.enabled:false}") boolean oauth2,
                              @Value("${sidis.oauth2.token-uri:}") String tokenUri,
                              @Value("${sidis.oauth2.client-id:}") String clientId,
                              @Value("${sidis.oauth2.client-secret:}") String clientSecret,
                              JwtUtils jwtUtils,
                              ClusterConfig clusterConfig) {
        this.oauth2 = oauth2;
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.jwtUtils = jwtUtils;
        this.clusterConfig = clusterConfig;
    }

    /** Value for the Authorization header. */
    public String bearer() {
        if (!oauth2) {
            return "Bearer " + jwtUtils.generateServiceToken(clusterConfig.getSelfName());
        }
        return "Bearer " + clientCredentialsToken();
    }

    private synchronized String clientCredentialsToken() {
        if (cachedToken != null && Instant.now().isBefore(cachedUntil)) {
            return cachedToken;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        Map<?, ?> response = restClient.post().uri(tokenUri)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(Map.class);
        if (response == null || !(response.get("access_token") instanceof String token)) {
            throw new IllegalStateException("Keycloak token endpoint returned no access_token");
        }
        long expiresIn = response.get("expires_in") instanceof Number n ? n.longValue() : 60;
        cachedToken = token;
        cachedUntil = Instant.now().plusSeconds(Math.max(0, expiresIn - 30)); // renew 30 s before expiry
        return token;
    }
}
