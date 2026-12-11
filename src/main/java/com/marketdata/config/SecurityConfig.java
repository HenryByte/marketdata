package com.marketdata.config;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Reading and subscribing to prices is open to anyone; everything else, including publishing over REST or WebSocket,
 * needs a user with the {@code PUBLISHER} role. Users are listed in {@link UsersConfig}.
 */
@Configuration
@EnableConfigurationProperties(UsersConfig.class)
class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET,
                                "/api/market-data/**", "/actuator/health/**", "/actuator/info",
                                "/ws/subscribe").permitAll()
                        .anyRequest().hasRole("PUBLISHER"))
                .httpBasic(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // No cookies to forge, and publishers are not browsers sending form posts.
                .csrf(AbstractHttpConfigurer::disable)
                .build();
    }

    @Bean
    UserDetailsService userDetailsService(UsersConfig config) {
        return new InMemoryUserDetailsManager(config.users().entrySet().stream()
                .map(entry -> userDetails(entry.getKey(), entry.getValue()))
                .toList());
    }

    private static UserDetails userDetails(String name, UsersConfig.User user) {
        String password = user.password();
        if (password.isBlank()) {
            password = UUID.randomUUID().toString();
            log.warn("No password set for user {}, using generated password: {}", name, password);
        }
        return User.withUsername(name)
                // Clients log in on every REST request, so a slow hash of a plain-text setting isn't worth it.
                .password(password.startsWith("{") ? password : "{noop}" + password)
                .roles(user.roles().toArray(String[]::new))
                .build();
    }
}
