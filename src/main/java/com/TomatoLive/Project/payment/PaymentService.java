package com.TomatoLive.Project.payment;

import com.TomatoLive.Project.common.error.ApiException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

@Service
public class PaymentService {

	private static final long MAX_TIMESTAMP_DRIFT_SECONDS = 300;

	private final JdbcClient jdbc;
	private final ObjectMapper objectMapper;
	private final byte[] webhookSecretBytes;

	public PaymentService(
			JdbcClient jdbc,
			ObjectMapper objectMapper,
			@Value("${app.webhook-secret}") String webhookSecret) {
		this.jdbc = jdbc;
		this.objectMapper = objectMapper;
		this.webhookSecretBytes = webhookSecret.getBytes(StandardCharsets.UTF_8);
	}

	@Transactional
	public void handleWebhook(String signatureHeader, String rawBody) {
		verifySignature(signatureHeader, rawBody);

		WebhookEvent event = parseEvent(rawBody);
		if (event.id() == null || event.id().isBlank()
				|| !"payment.succeeded".equals(event.type())
				|| event.data() == null
				|| event.data().orderId() == null
				|| event.data().amount() == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Invalid webhook payload");
		}

		BigDecimal orderTotal = jdbc.sql("SELECT total FROM orders WHERE id = :id")
				.param("id", event.data().orderId())
				.query(BigDecimal.class)
				.optional()
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Order not found"));

		if (event.data().amount().compareTo(orderTotal) != 0) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Payment amount does not match order total");
		}

		int inserted = jdbc.sql("""
				INSERT INTO payment_events (id, order_id, amount)
				VALUES (:id, :orderId, :amount)
				ON CONFLICT (id) DO NOTHING
				""")
				.param("id", event.id())
				.param("orderId", event.data().orderId())
				.param("amount", event.data().amount())
				.update();

		if (inserted == 1) {
			jdbc.sql("UPDATE orders SET payment_status = 'PAID' WHERE id = :orderId")
					.param("orderId", event.data().orderId())
					.update();
		}
	}

	private void verifySignature(String signatureHeader, String rawBody) {
		if (signatureHeader == null || signatureHeader.isBlank() || rawBody == null) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Missing webhook signature");
		}

		String tValue = null;
		String v1Value = null;
		for (String part : signatureHeader.split(",")) {
			String trimmed = part.trim();
			if (trimmed.startsWith("t=")) {
				tValue = trimmed.substring(2);
			} else if (trimmed.startsWith("v1=")) {
				v1Value = trimmed.substring(3);
			}
		}
		if (tValue == null || v1Value == null || v1Value.length() != 64) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Malformed webhook signature");
		}

		long timestamp;
		byte[] providedMac;
		try {
			timestamp = Long.parseLong(tValue);
			providedMac = HexFormat.of().parseHex(v1Value);
		} catch (IllegalArgumentException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Malformed webhook signature");
		}

		long now = Instant.now().getEpochSecond();
		if (Math.abs(now - timestamp) > MAX_TIMESTAMP_DRIFT_SECONDS) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Webhook timestamp expired");
		}

		byte[] expectedMac = hmacSha256(timestamp + "." + rawBody);
		if (!MessageDigest.isEqual(expectedMac, providedMac)) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid webhook signature");
		}
	}

	private byte[] hmacSha256(String payload) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(webhookSecretBytes, "HmacSHA256"));
			return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("HmacSHA256 unavailable", ex);
		}
	}

	private WebhookEvent parseEvent(String rawBody) {
		try {
			return objectMapper.readValue(rawBody, WebhookEvent.class);
		} catch (JacksonException ex) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Invalid webhook JSON");
		}
	}

	private record WebhookEvent(String id, String type, WebhookData data) {
	}

	private record WebhookData(@JsonProperty("order_id") Long orderId, BigDecimal amount) {
	}
}
