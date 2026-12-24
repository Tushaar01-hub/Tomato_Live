package com.TomatoLive.Project.payment;

import com.TomatoLive.Project.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WebhookTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcClient jdbc;

	@Value("${app.webhook-secret}")
	private String webhookSecret;

	@Test
	void validSignatureMarksPaidAndReplayIsProcessedOnce() throws Exception {
		long orderId = insertOrder("150.00");
		String body = """
				{"id":"evt_1","type":"payment.succeeded","data":{"order_id":%d,"amount":150.00}}
				""".formatted(orderId).trim();
		String sig = sign(Instant.now().getEpochSecond(), body, webhookSecret);

		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", sig)
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isOk());

		String paymentStatus = jdbc.sql("SELECT payment_status FROM orders WHERE id = :id")
				.param("id", orderId)
				.query(String.class)
				.single();
		assertThat(paymentStatus).isEqualTo("PAID");

		// Replay with the same event id returns 200 and keeps a single payment_events row
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", sig)
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isOk());

		Integer eventCount = jdbc.sql("SELECT COUNT(*) FROM payment_events WHERE id = 'evt_1'")
				.query(Integer.class)
				.single();
		assertThat(eventCount).isEqualTo(1);
	}

	@Test
	void rejectsForgedSignatureAndOldTimestampAndWrongAmount() throws Exception {
		long orderId = insertOrder("150.00");
		String body = """
				{"id":"evt_2","type":"payment.succeeded","data":{"order_id":%d,"amount":150.00}}
				""".formatted(orderId).trim();
		long now = Instant.now().getEpochSecond();

		// Forged signature
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", sign(now, body, "wrong-secret"))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		// Old timestamp (> 300s)
		long old = now - 301;
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", sign(old, body, webhookSecret))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		// Wrong amount
		String wrongAmountBody = """
				{"id":"evt_3","type":"payment.succeeded","data":{"order_id":%d,"amount":100.00}}
				""".formatted(orderId).trim();
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", sign(now, wrongAmountBody, webhookSecret))
						.contentType(MediaType.APPLICATION_JSON)
						.content(wrongAmountBody))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("BAD_REQUEST"));

		String paymentStatus = jdbc.sql("SELECT payment_status FROM orders WHERE id = :id")
				.param("id", orderId)
				.query(String.class)
				.single();
		assertThat(paymentStatus).isEqualTo("PENDING");
	}

	private long insertOrder(String total) {
		long customerId = jdbc.sql("INSERT INTO users (role) VALUES ('CUSTOMER') RETURNING id")
				.query(Long.class)
				.single();
		long restaurantId = jdbc.sql("INSERT INTO users (role, lat, lng) VALUES ('RESTAURANT', 12.97, 77.59) RETURNING id")
				.query(Long.class)
				.single();
		return jdbc.sql("""
				INSERT INTO orders (
				    status, total, customer_id, restaurant_id, idempotency_key,
				    pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, request_hash, items
				)
				VALUES (
				    'PLACED', CAST(:total AS NUMERIC(12,2)), :customerId, :restaurantId, :key,
				    12.97, 77.59, 12.98, 77.60, 'hash', CAST('[{"name":"Dosa","qty":1,"price":150.00}]' AS jsonb)
				)
				RETURNING id
				""")
				.param("total", total)
				.param("customerId", customerId)
				.param("restaurantId", restaurantId)
				.param("key", "wh-" + System.nanoTime())
				.query(Long.class)
				.single();
	}

	private static String sign(long timestamp, String rawBody, String secret) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		byte[] digest = mac.doFinal((timestamp + "." + rawBody).getBytes(StandardCharsets.UTF_8));
		return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(digest);
	}
}
