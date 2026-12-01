package dev.sagaorders.inventory.infrastructure.web;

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
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/** Inventory has no public API: admin endpoints only, role admin (spec section 6). */
@Configuration
@EnableConfigurationProperties(JwtSecurityProperties.class)
public class SecurityConfig {

    /** Health and metrics on the internal management port only (ADR-0009). */
    @Bean
    @Order(1)
    SecurityFilterChain management(HttpSecurity http, Environment env) throws Exception {
        return ManagementSecurity.chain(http, env);
    }

    @Bean
    @Order(2)
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        ApiSecurity.apply(http).authorizeHttpRequests(a -> a
                .requestMatchers("/admin/v1/**").hasRole("admin")
                .dispatcherTypeMatchers(DispatcherType.ERROR).authenticated()
                .anyRequest().denyAll());
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtSecurityProperties props, SslBundles bundles) {
        return KeycloakJwt.decoder(props, bundles);
    }
}
