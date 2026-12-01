package dev.sagaorders.websecurity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.Objects;

/**
 * The management port (ADR-0009): health and Prometheus need no token because their callers
 * (Compose health checks, Prometheus) cannot present one. They are protected by reachability
 * instead: the port (HTTPS, like the API) is on the Compose network only, never published, and this
 * chain grants access solely to requests that actually arrived on it. Every other path on the
 * port is denied, and the public chain still denies /actuator on the API port.
 */
public final class ManagementSecurity {

    private ManagementSecurity() {
    }

    public static SecurityFilterChain chain(HttpSecurity http, Environment env) throws Exception {
        RequestMatcher onManagementPort = request -> arrivedOnManagementPort(request, env);
        AuthorizationManager<RequestAuthorizationContext> managementPortOnly =
                (auth, ctx) -> new AuthorizationDecision(arrivedOnManagementPort(ctx.getRequest(), env));
        return http
                .securityMatcher(onManagementPort)
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus")
                        .access(managementPortOnly)
                        .anyRequest().denyAll())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable())
                .build();
    }

    private static boolean arrivedOnManagementPort(HttpServletRequest request, Environment env) {
        // Read lazily: with a random port in tests the value is only known after startup.
        Integer port = env.getProperty("local.management.port", Integer.class);
        return port != null && port != 0 && Objects.equals(port, request.getLocalPort());
    }
}
