
package ma.ensias.devpilot.gitserver.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            @Value("${devpilot.security.api-key:}") String apiKey,
            @Value("${devpilot.security.snapshot-api-key:}") String snapshotApiKey
    ) throws Exception {

        http
                .csrf(csrf -> csrf.disable())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/mcp", "/mcp/**").permitAll()
                        .requestMatchers("/internal/workspace-snapshots").permitAll()
                        .anyRequest().denyAll()
                )
                .addFilterBefore(
                        new ApiKeyFilter(apiKey, snapshotApiKey),
                        UsernamePasswordAuthenticationFilter.class
                );

        return http.build();
    }

    static class ApiKeyFilter extends OncePerRequestFilter {

        private final String expectedApiKey;
        private final String expectedSnapshotApiKey;

        ApiKeyFilter(
                String expectedApiKey,
                String expectedSnapshotApiKey
        ) {
            this.expectedApiKey = expectedApiKey;
            this.expectedSnapshotApiKey = expectedSnapshotApiKey;
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            String path = request.getServletPath();
            return !(path.equals("/mcp")
                    || path.startsWith("/mcp/")
                    || path.equals("/internal/workspace-snapshots"));
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain filterChain
        ) throws ServletException, IOException {

            String providedKey = request.getHeader(HttpHeaders.AUTHORIZATION);
            boolean snapshotEndpoint = request.getServletPath()
                    .equals("/internal/workspace-snapshots");
            String expectedKey = snapshotEndpoint
                    ? expectedSnapshotApiKey
                    : expectedApiKey;

            boolean valid = expectedKey != null
                    && !expectedKey.isBlank()
                    && providedKey != null
                    && MessageDigest.isEqual(
                    expectedKey.getBytes(StandardCharsets.UTF_8),
                    providedKey.getBytes(StandardCharsets.UTF_8)
            );

            if (!valid) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType(snapshotEndpoint
                        ? MediaType.APPLICATION_JSON_VALUE
                        : MediaType.TEXT_PLAIN_VALUE);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                response.getWriter().write(snapshotEndpoint
                        ? "{\"errorCode\":\"AUTHENTICATION_REQUIRED\","
                                + "\"message\":\"Service authentication required\"}"
                        : "Invalid or missing MCP API key");
                return;
            }

            filterChain.doFilter(request, response);
        }
    }
}
