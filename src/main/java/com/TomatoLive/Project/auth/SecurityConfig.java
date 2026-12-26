package com.TomatoLive.Project.auth;

import com.TomatoLive.Project.common.error.ApiError;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

	private static final String[] PUBLIC = {
			"/docs",
			"/docs/**",
			"/swagger-ui/**",
			"/v3/api-docs",
			"/v3/api-docs/**",
			"/actuator/health",
			"/actuator/health/**"
	};

	private final ObjectMapper objectMapper;

	public SecurityConfig(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		http
				.csrf(AbstractHttpConfigurer::disable)
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(auth -> auth
						.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
						.requestMatchers(PUBLIC).permitAll()
						.requestMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll()
						.requestMatchers(HttpMethod.POST, "/api/orders").hasRole("CUSTOMER")
						.requestMatchers(HttpMethod.POST, "/api/orders/*/status").hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN")
						.requestMatchers(HttpMethod.GET, "/api/orders/*/track").hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN")
						.requestMatchers(HttpMethod.GET, "/api/orders/*").hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN")
						.requestMatchers(HttpMethod.POST, "/api/riders/*/location").hasAnyRole("RIDER", "ADMIN")
						.requestMatchers(HttpMethod.GET, "/api/riders/*/offers").hasAnyRole("RIDER", "ADMIN")
						.requestMatchers(HttpMethod.POST, "/api/riders/*/offers/*/accept").hasAnyRole("RIDER", "ADMIN")
						.requestMatchers(HttpMethod.POST, "/api/support/ask").hasAnyRole("CUSTOMER", "ADMIN")
						.requestMatchers(HttpMethod.GET, "/api/admin/delays").hasRole("ADMIN")
						.requestMatchers(HttpMethod.POST, "/api/eval/actors").permitAll()
						.anyRequest().hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"))
				.exceptionHandling(errors -> errors
						.authenticationEntryPoint(this::unauthorized)
						.accessDeniedHandler(this::forbidden))
				.oauth2ResourceServer(oauth2 -> oauth2
						.authenticationEntryPoint(this::unauthorized)
						.accessDeniedHandler(this::forbidden)
						.bearerTokenResolver(bearerTokenResolver())
						.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())));
		return http.build();
	}

	@Bean
	JwtDecoder jwtDecoder(@Value("${app.jwt-secret}") String secret) {
		byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
		if (secretBytes.length < 32) {
			throw new IllegalStateException("app.jwt-secret must be at least 32 bytes for HS256");
		}
		SecretKey key = new SecretKeySpec(secretBytes, "HmacSHA256");
		return NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
	}

	@Bean
	BearerTokenResolver bearerTokenResolver() {
		DefaultBearerTokenResolver headerResolver = new DefaultBearerTokenResolver();
		return request -> {
			String token = headerResolver.resolve(request);
			if (token != null) {
				return token;
			}
			if ("GET".equalsIgnoreCase(request.getMethod())
					&& request.getRequestURI().matches("/api/orders/\\d+/track")) {
				String queryToken = request.getParameter("access_token");
				if (queryToken != null && !queryToken.isBlank()) {
					return queryToken;
				}
			}
			return null;
		};
	}

	@Bean
	JwtAuthenticationConverter jwtAuthenticationConverter() {
		JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
		converter.setJwtGrantedAuthoritiesConverter(new JwtRolesConverter());
		return converter;
	}

	private void unauthorized(HttpServletRequest request, HttpServletResponse response, RuntimeException ex)
			throws IOException {
		write(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
	}

	private void forbidden(HttpServletRequest request, HttpServletResponse response, RuntimeException ex)
			throws IOException {
		write(response, HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
	}

	private void write(HttpServletResponse response, HttpStatus status, String code, String message) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		objectMapper.writeValue(response.getOutputStream(), new ApiError(code, message, Map.of()));
	}
}
