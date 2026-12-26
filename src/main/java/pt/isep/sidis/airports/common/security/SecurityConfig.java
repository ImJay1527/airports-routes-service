package pt.isep.sidis.airports.common.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final AuthTokenFilter authTokenFilter;
    private final AuditLogFilter auditLogFilter;
    private final ObjectProvider<JwtDecoder> keycloakDecoder;
    private final ObjectProvider<InternalMtlsFilter> internalMtlsFilter;

    public SecurityConfig(AuthTokenFilter authTokenFilter, AuditLogFilter auditLogFilter,
                          ObjectProvider<JwtDecoder> keycloakDecoder,
                          ObjectProvider<InternalMtlsFilter> internalMtlsFilter) {
        this.authTokenFilter = authTokenFilter;
        this.auditLogFilter = auditLogFilter;
        this.keycloakDecoder = keycloakDecoder;
        this.internalMtlsFilter = internalMtlsFilter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint(
                        (req, res, ex) -> res.sendError(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers("/actuator/health/**").permitAll()
                        // scraped by Prometheus inside the cluster (no user data, only metrics)
                        .requestMatchers("/actuator/prometheus").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/error").permitAll()
                        // service-to-service only: never callable with a normal user token
                        .requestMatchers("/internal/**").hasRole(JwtUtils.SERVICE_ROLE)
                        .anyRequest().authenticated());

        JwtDecoder decoder = keycloakDecoder.getIfAvailable();
        if (decoder != null) {
            // oauth2 profile: Keycloak access tokens only
            http.oauth2ResourceServer(o -> o
                    .authenticationEntryPoint((req, res, ex) ->
                            res.sendError(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized"))
                    .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(new KeycloakRolesConverter())));
            http.addFilterAfter(auditLogFilter, BearerTokenAuthenticationFilter.class);
        } else {
            http.addFilterBefore(authTokenFilter, UsernamePasswordAuthenticationFilter.class);
            http.addFilterAfter(auditLogFilter, AuthTokenFilter.class);
        }
        // tls profile: /internal/** also needs the client certificate of an allowed service
        internalMtlsFilter.ifAvailable(filter -> http.addFilterBefore(filter, UsernamePasswordAuthenticationFilter.class));
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
