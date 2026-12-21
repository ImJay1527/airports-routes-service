package pt.isep.sidis.airports.common.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.util.List;

/**
 * Keycloak resource server (A3 WP4), active with the oauth2 profile. Without it the A2 shared-secret tokens are used.
 */
@Configuration
@ConditionalOnProperty(name = "sidis.oauth2.enabled", havingValue = "true")
public class OAuth2ResourceServerConfig {

    @Bean
    public JwtDecoder jwtDecoder(@Value("${sidis.oauth2.jwk-set-uri}") String jwkSetUri,
                                 @Value("${sidis.oauth2.issuer-uri}") String issuerUri,
                                 @Value("${sidis.oauth2.audience}") String audience) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        JwtClaimValidator<List<String>> audienceValidator =
                new JwtClaimValidator<>("aud", aud -> aud != null && aud.contains(audience));
        // createDefaultWithIssuer also checks the expiration (exp/nbf)
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuerUri), audienceValidator));
        return decoder;
    }
}
