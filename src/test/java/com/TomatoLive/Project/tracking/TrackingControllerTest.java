package com.TomatoLive.Project.tracking;

import com.TomatoLive.Project.TestcontainersConfiguration;
import com.TomatoLive.Project.auth.JwtTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class TrackingControllerTest {

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private JwtTokenService tokenService;

	private final HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.build();

	@Test
	void strangerGetsForbidden() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long strangerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long orderId = insertOrder(customerId, restaurantId);
		String strangerToken = tokenService.createToken(strangerId, "CUSTOMER");

		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/track"))
				.header("Authorization", "Bearer " + strangerToken)
				.timeout(Duration.ofSeconds(5))
				.GET()
				.build();

		HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(403);
	}

	@Test
	void streamReceivesInitialAndUpdatedStatusEvents() throws Exception {
		long customerId = insertUser("CUSTOMER");
		long restaurantId = insertUser("RESTAURANT");
		long orderId = insertOrder(customerId, restaurantId);
		String customerToken = tokenService.createToken(customerId, "CUSTOMER");
		String restaurantToken = tokenService.createToken(restaurantId, "RESTAURANT");

		HttpRequest streamRequest = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/track?access_token=" + customerToken))
				.header("Accept", "text/event-stream")
				.timeout(Duration.ofSeconds(10))
				.GET()
				.build();

		HttpResponse<InputStream> response = httpClient.send(streamRequest, HttpResponse.BodyHandlers.ofInputStream());
		assertThat(response.statusCode()).isEqualTo(200);

		try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
			List<String> initialLines = readUntilDataLine(reader, "PLACED");
			assertThat(initialLines).anyMatch(line -> line.contains("event:status"));
			assertThat(initialLines).anyMatch(line -> line.contains("\"status\":\"PLACED\""));

			HttpRequest statusRequest = HttpRequest.newBuilder()
					.uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/status"))
					.header("Authorization", "Bearer " + restaurantToken)
					.header("Content-Type", "application/json")
					.timeout(Duration.ofSeconds(5))
					.POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"ACCEPTED\"}"))
					.build();

			HttpResponse<String> statusResponse = httpClient.send(statusRequest, HttpResponse.BodyHandlers.ofString());
			assertThat(statusResponse.statusCode()).isEqualTo(200);

			List<String> updateLines = readUntilDataLine(reader, "ACCEPTED");
			assertThat(updateLines).anyMatch(line -> line.contains("event:status"));
			assertThat(updateLines).anyMatch(line -> line.contains("\"status\":\"ACCEPTED\""));
		}
	}

	private static List<String> readUntilDataLine(BufferedReader reader, String expectedText) throws Exception {
		return CompletableFuture.supplyAsync(() -> {
			try {
				List<String> lines = new ArrayList<>();
				String line;
				while ((line = reader.readLine()) != null) {
					lines.add(line);
					if (line.startsWith("data:") && line.contains(expectedText)) {
						return lines;
					}
				}
				throw new IllegalStateException("Stream ended before seeing " + expectedText);
			} catch (Exception ex) {
				throw new RuntimeException(ex);
			}
		}).get(5, TimeUnit.SECONDS);
	}

	private long insertUser(String role) {
		return jdbc.sql("INSERT INTO users (role, lat, lng) VALUES (:role, 12.9716, 77.5946) RETURNING id")
				.param("role", role)
				.query(Long.class)
				.single();
	}

	private long insertOrder(long customerId, long restaurantId) {
		return jdbc.sql("""
				INSERT INTO orders (
				    status, payment_status, total, customer_id, restaurant_id, idempotency_key,
				    pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, request_hash, items
				)
				VALUES (
				    'PLACED', 'PAID', 100.00, :customerId, :restaurantId, :key,
				    12.9716, 77.5946, 12.9800, 77.6000, 'hash', CAST('[{"name":"Dosa","qty":1,"price":100.00}]' AS jsonb)
				)
				RETURNING id
				""")
				.param("customerId", customerId)
				.param("restaurantId", restaurantId)
				.param("key", "trk-" + System.nanoTime())
				.query(Long.class)
				.single();
	}
}
