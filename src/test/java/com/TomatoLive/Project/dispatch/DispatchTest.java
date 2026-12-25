package com.TomatoLive.Project.dispatch;

import com.TomatoLive.Project.TestcontainersConfiguration;
import com.TomatoLive.Project.auth.JwtTokenService;
import com.TomatoLive.Project.rider.RiderLocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DispatchTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private RiderLocationService locationService;

	@Autowired
	private DispatchWorker dispatchWorker;

	@Autowired
	private JwtTokenService tokenService;

	@Autowired
	private StringRedisTemplate redis;

	@BeforeEach
	void resetState() {
		redis.delete(List.of("riders:geo", "riders:lastseen"));
		jdbc.sql("DELETE FROM dispatch_jobs").update();
		jdbc.sql("DELETE FROM offers").update();
		jdbc.sql("DELETE FROM orders").update();
		jdbc.sql("DELETE FROM riders").update();
		jdbc.sql("DELETE FROM users").update();
	}

	@Test
	void riderCapacityIsNeverExceededAcrossFiveReadyOrders() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long riderId = insertRider(2);
		locationService.recordLocation(riderId, 12.9716, 77.5946);

		for (int i = 0; i < 5; i++) {
			long orderId = insertReadyOrder(customerId, restaurantId);
			enqueueJob(orderId);
		}

		dispatchWorker.processDueJobs();

		Integer liveOffers = jdbc.sql(
						"SELECT COUNT(*) FROM offers WHERE rider_id = :id AND status IN ('PENDING', 'ACCEPTED')")
				.param("id", riderId)
				.query(Integer.class)
				.single();
		Integer load = jdbc.sql("SELECT load FROM riders WHERE id = :id")
				.param("id", riderId)
				.query(Integer.class)
				.single();

		assertThat(liveOffers).isEqualTo(2);
		assertThat(load).isEqualTo(2);

		mockMvc.perform(get("/api/riders/" + riderId + "/offers")
						.header("Authorization", "Bearer " + tokenService.createToken(riderId, "RIDER")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.offers.length()").value(2));
	}

	@Test
	void twentyThreadsAcceptingSameOfferProducesExactlyOneSuccess() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long riderId = insertRider(2);
		long orderId = insertReadyOrder(customerId, restaurantId);
		locationService.recordLocation(riderId, 12.9716, 77.5946);
		enqueueJob(orderId);

		dispatchWorker.processDueJobs();

		long offerId = jdbc.sql("SELECT id FROM offers WHERE order_id = :orderId")
				.param("orderId", orderId)
				.query(Long.class)
				.single();
		String riderToken = tokenService.createToken(riderId, "RIDER");

		int threads = 20;
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Integer>> tasks = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				tasks.add(() -> {
					ready.countDown();
					start.await();
					MvcResult result = mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
									.header("Authorization", "Bearer " + riderToken))
							.andReturn();
					return result.getResponse().getStatus();
				});
			}

			List<Future<Integer>> futures = new ArrayList<>();
			for (Callable<Integer> task : tasks) {
				futures.add(pool.submit(task));
			}
			ready.await();
			start.countDown();

			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> future : futures) {
				statuses.add(future.get());
			}

			assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
			assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(threads - 1);
		} finally {
			pool.shutdownNow();
		}
	}

	@Test
	void acceptingAfterExpiryReturnsConflictAndWorkerReleasesCapacity() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long riderId = insertRider(1);
		long orderId = insertReadyOrder(customerId, restaurantId);
		locationService.recordLocation(riderId, 12.9716, 77.5946);
		enqueueJob(orderId);

		dispatchWorker.processDueJobs();

		long offerId = jdbc.sql("SELECT id FROM offers WHERE order_id = :orderId")
				.param("orderId", orderId)
				.query(Long.class)
				.single();

		// Expire the offer and make the job due again, then take the rider offline
		jdbc.sql("UPDATE offers SET expires_at = now() - interval '1 second' WHERE id = :id")
				.param("id", offerId)
				.update();
		jdbc.sql("UPDATE dispatch_jobs SET run_at = now() - interval '1 second' WHERE order_id = :orderId")
				.param("orderId", orderId)
				.update();
		redis.delete(List.of("riders:geo", "riders:lastseen"));

		mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
						.header("Authorization", "Bearer " + tokenService.createToken(riderId, "RIDER")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("OFFER_EXPIRED_OR_TAKEN"));

		dispatchWorker.processDueJobs();

		String offerStatus = jdbc.sql("SELECT status FROM offers WHERE id = :id")
				.param("id", offerId)
				.query(String.class)
				.single();
		Integer load = jdbc.sql("SELECT load FROM riders WHERE id = :id")
				.param("id", riderId)
				.query(Integer.class)
				.single();

		assertThat(offerStatus).isEqualTo("EXPIRED");
		assertThat(load).isEqualTo(0);
	}

	@Test
	void expiredOfferMovesToNextNearestRider() {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long rider1 = insertRider(1);
		long rider2 = insertRider(1);
		long orderId = insertReadyOrder(customerId, restaurantId);

		locationService.recordLocation(rider1, 12.9720, 77.5946);
		locationService.recordLocation(rider2, 12.9800, 77.5946);
		enqueueJob(orderId);

		dispatchWorker.processDueJobs();

		Long firstOfferRider = jdbc.sql("SELECT rider_id FROM offers WHERE order_id = :orderId AND status = 'PENDING'")
				.param("orderId", orderId)
				.query(Long.class)
				.single();
		assertThat(firstOfferRider).isEqualTo(rider1);

		jdbc.sql("UPDATE offers SET expires_at = now() - interval '1 second' WHERE order_id = :orderId")
				.param("orderId", orderId)
				.update();
		jdbc.sql("UPDATE dispatch_jobs SET run_at = now() - interval '1 second' WHERE order_id = :orderId")
				.param("orderId", orderId)
				.update();

		dispatchWorker.processDueJobs();

		Long secondOfferRider = jdbc.sql("SELECT rider_id FROM offers WHERE order_id = :orderId AND status = 'PENDING'")
				.param("orderId", orderId)
				.query(Long.class)
				.single();
		assertThat(secondOfferRider).isEqualTo(rider2);
		assertThat(jdbc.sql("SELECT load FROM riders WHERE id = :id").param("id", rider1).query(Integer.class).single())
				.isEqualTo(0);
		assertThat(jdbc.sql("SELECT load FROM riders WHERE id = :id").param("id", rider2).query(Integer.class).single())
				.isEqualTo(1);
	}

	@Test
	void concurrentProcessingOfSameJobCreatesExactlyOneOffer() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long rider1 = insertRider(1);
		long rider2 = insertRider(1);
		long orderId = insertReadyOrder(customerId, restaurantId);

		locationService.recordLocation(rider1, 12.9720, 77.5946);
		locationService.recordLocation(rider2, 12.9800, 77.5946);
		enqueueJob(orderId);

		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < 2; i++) {
				futures.add(pool.submit(() -> {
					ready.countDown();
					start.await();
					dispatchWorker.processDueJobs();
					return null;
				}));
			}
			ready.await();
			start.countDown();
			for (Future<?> future : futures) {
				future.get();
			}
		} finally {
			pool.shutdownNow();
		}

		Integer offerCount = jdbc.sql("SELECT COUNT(*) FROM offers WHERE order_id = :orderId")
				.param("orderId", orderId)
				.query(Integer.class)
				.single();
		assertThat(offerCount).isEqualTo(1);
	}

	private long insertUser(String role) {
		return jdbc.sql("INSERT INTO users (role, lat, lng) VALUES (:role, 12.9716, 77.5946) RETURNING id")
				.param("role", role)
				.query(Long.class)
				.single();
	}

	private long insertRider(int capacity) {
		long id = insertUser("RIDER");
		jdbc.sql("INSERT INTO riders (id, capacity) VALUES (:id, :capacity)")
				.param("id", id)
				.param("capacity", capacity)
				.update();
		return id;
	}

	private long insertReadyOrder(long customerId, long restaurantId) {
		return jdbc.sql("""
				INSERT INTO orders (
				    status, payment_status, total, customer_id, restaurant_id, idempotency_key,
				    pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, request_hash, items
				)
				VALUES (
				    'READY', 'PAID', 100.00, :customerId, :restaurantId, :key,
				    12.9716, 77.5946, 12.9800, 77.6000, 'hash', CAST('[{"name":"Dosa","qty":1,"price":100.00}]' AS jsonb)
				)
				RETURNING id
				""")
				.param("customerId", customerId)
				.param("restaurantId", restaurantId)
				.param("key", "disp-" + System.nanoTime())
				.query(Long.class)
				.single();
	}

	private void enqueueJob(long orderId) {
		jdbc.sql("INSERT INTO dispatch_jobs (order_id, status, run_at) VALUES (:orderId, 'PENDING', now())")
				.param("orderId", orderId)
				.update();
	}
}
