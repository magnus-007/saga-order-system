package dev.sagaorders.order.infrastructure.web;

import dev.sagaorders.websecurity.ApiSecurity;
import dev.sagaorders.websecurity.JwtSecurityProperties;
import dev.sagaorders.websecurity.KeycloakJwt;
import dev.sagaorders.websecurity.ManagementSecurity;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasAuthority;
import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasRole;

/**
 * Every endpoint needs a valid Keycloak JWT (spec sections 6 and 10). Anything not listed is
 * denied; there is no permitAll rule.
 */
@Configuration
@EnableConfigurationProperties({JwtSecurityProperties.class, OrderLimitsProperties.class})
public class SecurityConfig {

    /** Health and metrics on the internal management port only (ADR-0009). */
    @Bean
    @Order(1)
    SecurityFilterChain management(HttpSecurity http, Environment env) throws Exception {
        return ManagementSecurity.chain(http, env);
    }

    @Bean
    @Order(2)
    SecurityFilterChain api(HttpSecurity http, OrderLimitsProperties limits) throws Exception {
        ApiSecurity.apply(http)
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders")
                        .access(AuthorizationManagers.allOf(hasRole("customer"), hasAuthority("SCOPE_orders:write")))
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders", "/api/v1/orders/*").hasRole("customer")
                        .requestMatchers("/admin/v1/**").hasRole("admin")
                        // Error rendering for a request that already passed authorization above.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).authenticated()
                        .anyRequest().denyAll())
                // Size limit before the body is parsed; rate limit once the customer is known.
                .addFilterBefore(new BodySizeLimitFilter(limits.maxBodyBytes()), BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new OrderRateLimitFilter(limits.rateLimitPerMinute()), AuthorizationFilter.class);
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtSecurityProperties props, SslBundles bundles) {
        return KeycloakJwt.decoder(props, bundles);
    }
}
