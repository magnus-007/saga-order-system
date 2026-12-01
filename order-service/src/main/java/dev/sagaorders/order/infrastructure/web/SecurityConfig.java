package dev.sagaorders.order.infrastructure.web;

import jakarta.servlet.DispatcherType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasAuthority;
import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasRole;

/**
 * Every endpoint needs a valid Keycloak JWT (spec sections 6 and 10). Anything not listed is
 * denied; there is no permitAll rule.
 */
@Configuration
@EnableConfigurationProperties({SecurityProperties.class, OrderLimitsProperties.class})
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, OrderLimitsProperties limits) throws Exception {
        var entryPoint = new BearerTokenAuthenticationEntryPoint();
        var deniedHandler = new BearerTokenAccessDeniedHandler();
        http
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders")
                        .access(AuthorizationManagers.allOf(hasRole("customer"), hasAuthority("SCOPE_orders:write")))
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders", "/api/v1/orders/*").hasRole("customer")
                        .requestMatchers("/admin/v1/**").hasRole("admin")
                        // Error rendering for a request that already passed authorization above.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(keycloakAuthorities()))
                        .authenticationEntryPoint((req, res, ex) -> {
                            entryPoint.commence(req, res, ex); // sets WWW-Authenticate
                            ProblemJson.write(res, 401, "Unauthorized", "A valid bearer token is required");
                        })
                        .accessDeniedHandler((req, res, ex) -> {
                            deniedHandler.handle(req, res, ex);
                            ProblemJson.write(res, 403, "Forbidden", "The token lacks the required scope or role");
                        }))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> {
                            entryPoint.commence(req, res, ex);
                            ProblemJson.write(res, 401, "Unauthorized", "A valid bearer token is required");
                        })
                        .accessDeniedHandler((req, res, ex) -> {
                            deniedHandler.handle(req, res, ex);
                            ProblemJson.write(res, 403, "Forbidden", "The token lacks the required scope or role");
                        }))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Stateless bearer-token API: no cookies, so no CSRF exposure.
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable())
                // Size limit before the body is parsed; rate limit once the customer is known.
                .addFilterBefore(new BodySizeLimitFilter(limits.maxBodyBytes()), BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new OrderRateLimitFilter(limits.rateLimitPerMinute()), AuthorizationFilter.class);
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(SecurityProperties props) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(props.jwkSetUri()).build();
        decoder.setJwtValidator(tokenValidator(props));
        return decoder;
    }

    /** Issuer, expiry/not-before (with default skew) and audience. Signature is checked by the decoder. */
    public static OAuth2TokenValidator<Jwt> tokenValidator(SecurityProperties props) {
        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>("aud",
                aud -> aud != null && aud.contains(props.audience()));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(props.issuer()), audience);
    }

    /** SCOPE_x from the scope claim plus ROLE_x from Keycloak's realm_access.roles. */
    static Converter<Jwt, AbstractAuthenticationToken> keycloakAuthorities() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
            Object realmAccess = jwt.getClaims().get("realm_access");
            if (realmAccess instanceof Map<?, ?> map && map.get("roles") instanceof Collection<?> roles) {
                roles.forEach(r -> authorities.add(new SimpleGrantedAuthority("ROLE_" + r)));
            }
            return authorities;
        });
        return converter;
    }
}
