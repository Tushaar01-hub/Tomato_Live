package com.TomatoLive.Project.support;

import com.TomatoLive.Project.TestcontainersConfiguration;
import com.TomatoLive.Project.auth.JwtTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, SupportTest.FakeLlmConfig.class})
class SupportTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private JwtTokenService tokenService;

	@Autowired
	private SupportTools supportTools;

	@Autowired
	private FakeLlmClient fakeLlmClient;

	@BeforeEach
	void reset() {
		fakeLlmClient.failNext = false;
		jdbc.sql("DELETE FROM order_status_history").update();
		jdbc.sql("DELETE FROM dispatch_jobs").update();
		jdbc.sql("DELETE FROM offers").update();
		jdbc.sql("DELETE FROM orders").update();
		jdbc.sql("DELETE FROM riders").update();
		jdbc.sql("DELETE FROM users").update();
	}

	@Test
	void askReturnsRealStatusAndHandlesAuthAndFallback() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long strangerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long orderId = insertOrder(customerId, restaurantId, null, "ACCEPTED", "PAID", 2);

		String customerToken = tokenService.createToken(customerId, "CUSTOMER");
		String strangerToken = tokenService.createToken(strangerId, "CUSTOMER");

		// Returns real DB status and runs tool call
		mockMvc.perform(post("/api/support/ask")
						.header("Authorization", "Bearer " + customerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"order_id\":" + orderId + ",\"question\":\"Where is my food?\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.order_id").value(orderId))
				.andExpect(jsonPath("$.status").value("ACCEPTED"))
				.andExpect(jsonPath("$.delay_reason").value("NONE"))
				.andExpect(jsonPath("$.tools_used[0]").value("get_order_status"));

		// Unknown order -> 404
		mockMvc.perform(post("/api/support/ask")
						.header("Authorization", "Bearer " + customerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"order_id\":999999,\"question\":\"Status?\"}"))
				.andExpect(status().isNotFound());

		// Another user's order -> 403
		mockMvc.perform(post("/api/support/ask")
						.header("Authorization", "Bearer " + strangerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"order_id\":" + orderId + ",\"question\":\"Status?\"}"))
				.andExpect(status().isForbidden());

		// Failing LLM -> 200 with deterministic fallback
		fakeLlmClient.failNext = true;
		mockMvc.perform(post("/api/support/ask")
						.header("Authorization", "Bearer " + customerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"order_id\":" + orderId + ",\"question\":\"Status?\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ACCEPTED"))
				.andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("Your order is ACCEPTED.")));
	}

	@Test
	void delayReasonsAndAdminDelaysEndpoint() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long riderId = insertRider();

		long onTime = insertOrder(customerId, restaurantId, null, "PLACED", "PAID", 1);
		long paymentPending = insertOrder(customerId, restaurantId, null, "PLACED", "PENDING", 10);
		long restaurantSlow = insertOrder(customerId, restaurantId, null, "ACCEPTED", "PAID", 25);
		long noRider = insertOrder(customerId, restaurantId, null, "READY", "PAID", 5);
		long riderNotAccepting = insertOrder(customerId, restaurantId, null, "READY", "PAID", 5);
		insertExpiredOffer(riderNotAccepting, riderId);
		insertExpiredOffer(riderNotAccepting, riderId);
		long riderSlow = insertOrder(customerId, restaurantId, riderId, "PICKED_UP", "PAID", 50);
		long delivered = insertOrder(customerId, restaurantId, riderId, "DELIVERED", "PAID", 90);

		assertThat(supportTools.getDelayFacts(onTime).get("delay_reason")).isEqualTo("NONE");
		assertThat(supportTools.getDelayFacts(paymentPending).get("delay_reason")).isEqualTo("PAYMENT_PENDING");
		assertThat(supportTools.getDelayFacts(restaurantSlow).get("delay_reason")).isEqualTo("RESTAURANT_SLOW");
		assertThat(supportTools.getDelayFacts(noRider).get("delay_reason")).isEqualTo("NO_RIDER_AVAILABLE");
		assertThat(supportTools.getDelayFacts(riderNotAccepting).get("delay_reason")).isEqualTo("RIDER_NOT_ACCEPTING");
		assertThat(supportTools.getDelayFacts(riderSlow).get("delay_reason")).isEqualTo("RIDER_SLOW");
		assertThat(supportTools.getDelayFacts(delivered).get("delay_reason")).isEqualTo("NONE");

		// /api/admin/delays is admin-only
		mockMvc.perform(get("/api/admin/delays")
						.header("Authorization", "Bearer " + tokenService.createToken(customerId, "CUSTOMER")))
				.andExpect(status().isForbidden());

		mockMvc.perform(get("/api/admin/delays")
						.header("Authorization", "Bearer " + tokenService.createToken(customerId, "ADMIN")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.counts.PAYMENT_PENDING").value(1))
				.andExpect(jsonPath("$.counts.RESTAURANT_SLOW").value(1))
				.andExpect(jsonPath("$.counts.NO_RIDER_AVAILABLE").value(1))
				.andExpect(jsonPath("$.counts.RIDER_NOT_ACCEPTING").value(1))
				.andExpect(jsonPath("$.counts.RIDER_SLOW").value(1))
				.andExpect(jsonPath("$.orders_by_reason.PAYMENT_PENDING[0]").value(paymentPending));
	}

	private long insertUser(String role) {
		return jdbc.sql("INSERT INTO users (role, lat, lng) VALUES (:role, 12.9716, 77.5946) RETURNING id")
				.param("role", role)
				.query(Long.class)
				.single();
	}

	private long insertRider() {
		long id = insertUser("RIDER");
		jdbc.sql("INSERT INTO riders (id, capacity) VALUES (:id, 2)").param("id", id).update();
		return id;
	}

	private long insertOrder(
			long customerId,
			long restaurantId,
			Long riderId,
			String status,
			String paymentStatus,
			int minutesAgo) {
		long id = jdbc.sql("""
				INSERT INTO orders (
				    status, payment_status, total, customer_id, restaurant_id, rider_id, idempotency_key,
				    pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, request_hash, items, created_at
				)
				VALUES (
				    :status, :paymentStatus, 100.00, :customerId, :restaurantId, :riderId, :key,
				    12.9716, 77.5946, 12.9800, 77.6000, 'hash',
				    CAST('[{"name":"Dosa","qty":1,"price":100.00}]' AS jsonb),
				    now() - make_interval(mins => :mins)
				)
				RETURNING id
				""")
				.param("status", status)
				.param("paymentStatus", paymentStatus)
				.param("customerId", customerId)
				.param("restaurantId", restaurantId)
				.param("riderId", riderId)
				.param("key", "sup-" + System.nanoTime())
				.param("mins", minutesAgo)
				.query(Long.class)
				.single();

		jdbc.sql("""
				INSERT INTO order_status_history (order_id, status, at)
				VALUES (:orderId, :status, now() - make_interval(mins => :mins))
				""")
				.param("orderId", id)
				.param("status", status)
				.param("mins", minutesAgo)
				.update();
		return id;
	}

	private void insertExpiredOffer(long orderId, long riderId) {
		jdbc.sql("""
				INSERT INTO offers (order_id, rider_id, status, expires_at)
				VALUES (:orderId, :riderId, 'EXPIRED', now() - interval '1 minute')
				""")
				.param("orderId", orderId)
				.param("riderId", riderId)
				.update();
	}

	@TestConfiguration
	static class FakeLlmConfig {
		@Bean
		@Primary
		FakeLlmClient fakeLlmClient() {
			return new FakeLlmClient();
		}
	}

	static class FakeLlmClient implements LlmClient {
		boolean failNext;

		@Override
		public boolean isAvailable() {
			return true;
		}

		@Override
		public LlmReply chat(String systemPrompt, List<LlmTurn> conversation, List<ToolSpec> tools) {
			if (failNext) {
				throw new RuntimeException("simulated failure");
			}
			boolean hasToolResult = conversation.stream().anyMatch(turn -> "tool".equals(turn.role()));
			if (!hasToolResult) {
				return new LlmReply("", List.of(new ToolCall("get_order_status", Map.of("order_id", 1),null)));
			}
			return new LlmReply("Your order is currently being prepared.", List.of());
		}
	}
}
