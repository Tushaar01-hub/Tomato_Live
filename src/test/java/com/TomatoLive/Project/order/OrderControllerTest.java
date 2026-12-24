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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private JwtTokenService tokenService;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void duplicateKeyReturnsOriginalOrderAndDifferentBodyReturnsConflict() throws Exception {
		long customerId = insertUser("CUSTOMER", null, null);
		long restaurantId = insertUser("RESTAURANT", 12.9716, 77.5946);
		long otherRestaurantId = insertUser("RESTAURANT", 12.9800, 77.6000);
		String token = tokenService.createToken(customerId, "CUSTOMER");

		String body = """
				{
				  "restaurant_id": %d,
				  "items": [
				    {"name": "Dosa", "qty": 2, "price": 120.50},
				    {"name": "Coffee", "qty": 1, "price": 45.00}
				  ],
				  "dropoff": {"lat": 12.9750, "lng": 77.5990}
				}
				""".formatted(restaurantId);

		MvcResult first = mockMvc.perform(post("/api/orders")
						.header("Authorization", "Bearer " + token)
						.header("Idempotency-Key", "idem-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.status").value("PLACED"))
				.andExpect(jsonPath("$.total").value(286.0))
				.andReturn();

		long firstId = objectMapper.readTree(first.getResponse().getContentAsString()).get("id").asLong();

		MvcResult replay = mockMvc.perform(post("/api/orders")
						.header("Authorization", "Bearer " + token)
						.header("Idempotency-Key", "idem-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.id").value(firstId))
				.andExpect(jsonPath("$.status").value("PLACED"))
				.andReturn();

		assertThat(objectMapper.readTree(replay.getResponse().getContentAsString()).get("id").asLong())
				.isEqualTo(firstId);

		String differentBody = """
				{
				  "restaurant_id": %d,
				  "items": [{"name": "Idli", "qty": 1, "price": 50.00}],
				  "dropoff": {"lat": 12.9750, "lng": 77.5990}
				}
				""".formatted(otherRestaurantId);

		mockMvc.perform(post("/api/orders")
						.header("Authorization", "Bearer " + token)
						.header("Idempotency-Key", "idem-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content(differentBody))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

		mockMvc.perform(get("/api/orders/" + firstId)
						.header("Authorization", "Bearer " + tokenService.createToken(otherRestaurantId, "RESTAURANT")))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));
	}

	@Test
	void concurrentSameKeyRequestsCreateSingleOrder() throws Exception {
		long customerId = insertUser("CUSTOMER", null, null);
		long restaurantId = insertUser("RESTAURANT", 12.9716, 77.5946);
		String token = tokenService.createToken(customerId, "CUSTOMER");

		String body = """
				{
				  "restaurant_id": %d,
				  "items": [{"name": "Biryani", "qty": 1, "price": 250.00}],
				  "dropoff": {"lat": 12.9750, "lng": 77.5990}
				}
				""".formatted(restaurantId);

		int threads = 5;
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Long>> tasks = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				tasks.add(() -> {
					ready.countDown();
					start.await();
					MvcResult result = mockMvc.perform(post("/api/orders")
									.header("Authorization", "Bearer " + token)
									.header("Idempotency-Key", "idem-concurrent")
									.contentType(MediaType.APPLICATION_JSON)
									.content(body))
							.andExpect(status().isCreated())
							.andReturn();
					JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
					return json.get("id").asLong();
				});
			}

			List<Future<Long>> futures = new ArrayList<>();
			for (Callable<Long> task : tasks) {
				futures.add(pool.submit(task));
			}
			ready.await();
			start.countDown();

			Set<Long> ids = futures.stream().map(f -> {
				try {
					return f.get();
				} catch (Exception ex) {
					throw new RuntimeException(ex);
				}
			}).collect(Collectors.toSet());

			assertThat(ids).hasSize(1);
			Integer count = jdbc.sql("SELECT COUNT(*) FROM orders WHERE customer_id = :cid AND idempotency_key = :key")
					.param("cid", customerId)
					.param("key", "idem-concurrent")
					.query(Integer.class)
					.single();
			assertThat(count).isEqualTo(1);
		} finally {
			pool.shutdownNow();
		}
	}

	private long insertUser(String role, Double lat, Double lng) {
		return jdbc.sql("INSERT INTO users (role, lat, lng) VALUES (:role, :lat, :lng) RETURNING id")
				.param("role", role)
				.param("lat", lat)
				.param("lng", lng)
				.query(Long.class)
				.single();
	}
}
