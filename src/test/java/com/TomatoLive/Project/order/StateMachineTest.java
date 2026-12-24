package com.TomatoLive.Project.order;

import com.TomatoLive.Project.TestcontainersConfiguration;
import com.TomatoLive.Project.auth.JwtTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class StateMachineTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private JwtTokenService tokenService;

	@Test
	void paymentRequiredAndHappyPathAndIllegalMoves() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long otherRestaurantId = insertUser("RESTAURANT");
		long riderId = insertUser("RIDER");
		long otherRiderId = insertUser("RIDER");
		long adminId = insertUser("CUSTOMER");

		long orderId = insertOrder(customerId, restaurantId, riderId, "PENDING");

		String restaurantToken = tokenService.createToken(restaurantId, "RESTAURANT");
		String otherRestaurantToken = tokenService.createToken(otherRestaurantId, "RESTAURANT");
		String riderToken = tokenService.createToken(riderId, "RIDER");
		String otherRiderToken = tokenService.createToken(otherRiderId, "RIDER");
		String customerToken = tokenService.createToken(customerId, "CUSTOMER");
		String adminToken = tokenService.createToken(adminId, "ADMIN");

		// Unpaid order cannot be accepted
		transition(orderId, "ACCEPTED", restaurantToken)
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("PAYMENT_REQUIRED"));

		// Wrong restaurant cannot accept
		transition(orderId, "ACCEPTED", otherRestaurantToken)
				.andExpect(status().isForbidden());

		// Skip state PLACED -> READY is illegal
		transition(orderId, "READY", restaurantToken)
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ILLEGAL_TRANSITION"));

		// Mark paid, then PLACED -> ACCEPTED -> READY
		jdbc.sql("UPDATE orders SET payment_status = 'PAID' WHERE id = :id").param("id", orderId).update();
		transition(orderId, "ACCEPTED", restaurantToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ACCEPTED"));

		// Repeating same status is illegal
		transition(orderId, "ACCEPTED", restaurantToken)
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ILLEGAL_TRANSITION"));

		transition(orderId, "READY", restaurantToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("READY"));

		// Customer cannot cancel once READY
		transition(orderId, "CANCELLED", customerToken)
				.andExpect(status().isForbidden());

		// Unassigned rider cannot pick up
		transition(orderId, "PICKED_UP", otherRiderToken)
				.andExpect(status().isForbidden());

		// Assigned rider completes READY -> PICKED_UP -> DELIVERED
		transition(orderId, "PICKED_UP", riderToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PICKED_UP"));

		// Cannot cancel once PICKED_UP (even as admin)
		transition(orderId, "CANCELLED", adminToken)
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("ILLEGAL_TRANSITION"));

		transition(orderId, "DELIVERED", riderToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DELIVERED"));
	}

	@Test
	void cancelRulesForCustomerAndAdmin() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long otherCustomerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long adminId = insertUser("CUSTOMER");

		String customerToken = tokenService.createToken(customerId, "CUSTOMER");
		String otherCustomerToken = tokenService.createToken(otherCustomerId, "CUSTOMER");
		String adminToken = tokenService.createToken(adminId, "ADMIN");

		long order1 = insertOrder(customerId, restaurantId, null, "PAID");
		transition(order1, "CANCELLED", otherCustomerToken)
				.andExpect(status().isForbidden());
		transition(order1, "CANCELLED", customerToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("CANCELLED"));

		long order2 = insertOrder(customerId, restaurantId, null, "PAID");
		jdbc.sql("UPDATE orders SET status = 'READY' WHERE id = :id").param("id", order2).update();
		transition(order2, "CANCELLED", adminToken)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("CANCELLED"));
	}

	private org.springframework.test.web.servlet.ResultActions transition(long orderId, String status, String token)
			throws Exception {
		return mockMvc.perform(post("/api/orders/" + orderId + "/status")
				.header("Authorization", "Bearer " + token)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"" + status + "\"}"));
	}

	private long insertUser(String role) {
		return jdbc.sql("INSERT INTO users (role, lat, lng) VALUES (:role, 12.97, 77.59) RETURNING id")
				.param("role", role)
				.query(Long.class)
				.single();
	}

	private long insertOrder(long customerId, long restaurantId, Long riderId, String paymentStatus) {
		return jdbc.sql("""
				INSERT INTO orders (
				    status, payment_status, total, customer_id, restaurant_id, rider_id, idempotency_key,
				    pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, request_hash, items
				)
				VALUES (
				    'PLACED', :paymentStatus, 100.00, :customerId, :restaurantId, :riderId, :key,
				    12.97, 77.59, 12.98, 77.60, 'hash', CAST('[{"name":"Dosa","qty":1,"price":100.00}]' AS jsonb)
				)
				RETURNING id
				""")
				.param("paymentStatus", paymentStatus)
				.param("customerId", customerId)
				.param("restaurantId", restaurantId)
				.param("riderId", riderId)
				.param("key", "sm-" + System.nanoTime())
				.query(Long.class)
				.single();
	}
}
