package com.TomatoLive.Project.auth;

import com.TomatoLive.Project.eval.EvalService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.http.MediaType;
import static org.mockito.ArgumentMatchers.any;
import com.TomatoLive.Project.eval.EvalActorsRequest;

@WebMvcTest(controllers = {
		com.TomatoLive.Project.order.OrderController.class,
		com.TomatoLive.Project.eval.EvalController.class
})
@AutoConfigureMockMvc
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt-secret=local-dev-secret-change-me-32-chars-min")
class SecurityConfigTest {

	private static final String SECRET = "local-dev-secret-change-me-32-chars-min";
	@MockitoBean
	private EvalService evalService;
	@MockitoBean
	private com.TomatoLive.Project.order.OrderService orderService;
	@Autowired
	private MockMvc mockMvc;

	@Test
	void missingTokenIsUnauthorized() throws Exception {
		mockMvc.perform(post("/api/orders"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
				.andExpect(jsonPath("$.message").value("Authentication required"))
				.andExpect(jsonPath("$.details").isMap());
	}

	@Test
	void badSignatureIsUnauthorized() throws Exception {
		mockMvc.perform(post("/api/orders").header("Authorization", "Bearer " + token("other-secret-key-that-is-long-enough", "customer")))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	void customerCanPlaceAnOrder() throws Exception {
		mockMvc.perform(post("/api/orders")
						.header("Authorization", "Bearer " + token(SECRET, "customer"))
						.header("Idempotency-Key", "security-test-order-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
                        {
                            "restaurant_id": 1,
                            "items": [
                                {
                                    "name": "Test Item",
                                    "qty": 1,
                                    "price": 100.00
                                }
                            ],
                            "dropoff": {
                                "lat": 28.6139,
                                "lng": 77.2090
                            }
                        }
                        """))
				.andExpect(status().isCreated());
	}

	@Test
	void riderCannotPlaceAnOrder() throws Exception {
		mockMvc.perform(post("/api/orders").header("Authorization", "Bearer " + token(SECRET, "rider")))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));
	}

	@Test
	void restaurantCanUpdateStatus() throws Exception {
		mockMvc.perform(post("/api/orders/9/status")
						.header("Authorization", "Bearer " + token(SECRET, "restaurant"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
                        {
                            "status": "ACCEPTED"
                        }
                        """))
				.andExpect(status().isOk());
	}

	@Test
	void customerCanCallUpdateStatus() throws Exception {
		mockMvc.perform(post("/api/orders/9/status")
						.header("Authorization", "Bearer " + token(SECRET, "CUSTOMER"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
                        {
                            "status": "ACCEPTED"
                        }
                        """))
				.andExpect(status().isOk());
	}

	@Test
	void riderCanReadOffers() throws Exception {
		mockMvc.perform(get("/api/riders/3/offers").header("Authorization", "Bearer " + token(SECRET, "rider")))
				.andExpect(status().isNotFound());
	}

	@Test
	void customerCannotReadOffers() throws Exception {
		mockMvc.perform(get("/api/riders/3/offers").header("Authorization", "Bearer " + token(SECRET, "customer")))
				.andExpect(status().isForbidden());
	}

	@Test
	void evalActorsIsPublic() throws Exception {
		mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
                    {
                        "riders": 1,
                        "restaurants": 1,
                        "customers": 1,
                        "near": {
                            "lat": 28.6139,
                            "lng": 77.2090
                        },
                        "rider_capacity": 2
                    }
                    """))
				.andExpect(status().isOk());
		verify(evalService).createActors(any(EvalActorsRequest.class));
	}

	@Test
	void publicPathsDoNotRequireAToken() throws Exception {
		mockMvc.perform(get("/docs")).andExpect(status().isNotFound());
		mockMvc.perform(get("/v3/api-docs")).andExpect(status().isNotFound());
		mockMvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
		mockMvc.perform(post("/api/payments/webhook")).andExpect(status().isNotFound());
	}

	private static String token(String secret, String role) throws Exception {
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.subject("user-1")
				.claim("roles", List.of(role))
				.expirationTime(Date.from(Instant.now().plusSeconds(300)))
				.build();
		SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
		jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
		return jwt.serialize();
	}
}
