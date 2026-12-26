package com.TomatoLive.Project.order;

import com.TomatoLive.Project.common.error.ApiException;
import com.TomatoLive.Project.order.CreateOrderRequest.Location;
import com.TomatoLive.Project.order.CreateOrderRequest.OrderItem;
import com.TomatoLive.Project.rider.RiderLocationService;
import com.TomatoLive.Project.rider.RiderLocationService.GeoPoint;
import com.TomatoLive.Project.tracking.TrackingService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

	private static final TypeReference<List<OrderItem>> ITEMS_TYPE = new TypeReference<>() {
	};

	private final JdbcClient jdbc;
	private final ObjectMapper objectMapper;
	private final ApplicationEventPublisher eventPublisher;
	private final RiderLocationService locationService;
	private final TrackingService trackingService;

	public OrderService(
			JdbcClient jdbc,
			ObjectMapper objectMapper,
			ApplicationEventPublisher eventPublisher,
			RiderLocationService locationService,
			TrackingService trackingService) {
		this.jdbc = jdbc;
		this.objectMapper = objectMapper;
		this.eventPublisher = eventPublisher;
		this.locationService = locationService;
		this.trackingService = trackingService;
	}

	@Transactional
	public OrderResponse createOrder(Authentication authentication, String idempotencyKey, CreateOrderRequest request) {
		if (idempotencyKey == null || idempotencyKey.isBlank()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Idempotency-Key header is required");
		}
		long customerId = parseUserId(authentication);

		RestaurantLocation restaurant = jdbc.sql(
						"SELECT lat, lng FROM users WHERE id = :id AND role = 'RESTAURANT'")
				.param("id", request.restaurantId())
				.query(RestaurantLocation.class)
				.optional()
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Restaurant not found"));
		if (restaurant.lat() == null || restaurant.lng() == null) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Restaurant location is missing");
		}

		List<OrderItem> normalizedItems = request.items().stream()
				.map(item -> new OrderItem(item.name(), item.qty(), item.price().setScale(2, RoundingMode.HALF_UP)))
				.toList();
		BigDecimal total = computeTotal(normalizedItems);
		String itemsJson = toJson(normalizedItems);
		String requestHash = hashRequest(new CreateOrderRequest(request.restaurantId(), normalizedItems, request.dropoff()));

		List<OrderRow> inserted = jdbc.sql("""
				INSERT INTO orders (
				    status, total, customer_id, restaurant_id, idempotency_key,
				    pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, request_hash, items
				)
				VALUES (
				    'PLACED', :total, :customerId, :restaurantId, :idempotencyKey,
				    :pickupLat, :pickupLng, :dropoffLat, :dropoffLng, :requestHash, CAST(:items AS jsonb)
				)
				ON CONFLICT (customer_id, idempotency_key) DO NOTHING
				RETURNING id, status, payment_status, total, customer_id, restaurant_id, rider_id,
				          pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, items::text AS items_json, request_hash
				""")
				.param("total", total)
				.param("customerId", customerId)
				.param("restaurantId", request.restaurantId())
				.param("idempotencyKey", idempotencyKey)
				.param("pickupLat", restaurant.lat())
				.param("pickupLng", restaurant.lng())
				.param("dropoffLat", request.dropoff().lat())
				.param("dropoffLng", request.dropoff().lng())
				.param("requestHash", requestHash)
				.param("items", itemsJson)
				.query(OrderRow.class)
				.list();

		if (!inserted.isEmpty()) {
			OrderRow created = inserted.getFirst();
			recordStatusHistory(created.id(), created.status());
			return toResponse(created);
		}

		OrderRow existing = jdbc.sql("""
				SELECT id, status, payment_status, total, customer_id, restaurant_id, rider_id,
				       pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, items::text AS items_json, request_hash
				FROM orders
				WHERE customer_id = :customerId AND idempotency_key = :idempotencyKey
				""")
				.param("customerId", customerId)
				.param("idempotencyKey", idempotencyKey)
				.query(OrderRow.class)
				.single();

		if (!existing.requestHash().equals(requestHash)) {
			throw new ApiException(
					HttpStatus.CONFLICT,
					"IDEMPOTENCY_KEY_REUSED",
					"Idempotency-Key was already used with a different request");
		}
		return toResponse(existing);
	}

	public OrderResponse getOrder(long orderId, Authentication authentication) {
		OrderRow row = jdbc.sql("""
				SELECT id, status, payment_status, total, customer_id, restaurant_id, rider_id,
				       pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, items::text AS items_json, request_hash
				FROM orders
				WHERE id = :id
				""")
				.param("id", orderId)
				.query(OrderRow.class)
				.optional()
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Order not found"));

		if (!canAccess(row, authentication)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
		}
		return toResponse(row);
	}

	@Transactional
	public OrderResponse updateStatus(long orderId, OrderStatus targetStatus, Authentication authentication) {
		OrderRow row = jdbc.sql("""
				SELECT id, status, payment_status, total, customer_id, restaurant_id, rider_id,
				       pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, items::text AS items_json, request_hash
				FROM orders
				WHERE id = :id
				""")
				.param("id", orderId)
				.query(OrderRow.class)
				.optional()
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Order not found"));

		OrderStatus currentStatus = OrderStatus.valueOf(row.status());
		OrderStateMachine.validate(
				currentStatus,
				targetStatus,
				row.paymentStatus(),
				row.customerId(),
				row.restaurantId(),
				row.riderId(),
				authentication);

		List<OrderRow> updated = jdbc.sql("""
				UPDATE orders
				SET status = :to
				WHERE id = :id AND status = :from
				RETURNING id, status, payment_status, total, customer_id, restaurant_id, rider_id,
				          pickup_lat, pickup_lng, dropoff_lat, dropoff_lng, items::text AS items_json, request_hash
				""")
				.param("to", targetStatus.name())
				.param("id", orderId)
				.param("from", currentStatus.name())
				.query(OrderRow.class)
				.list();

		if (updated.isEmpty()) {
			throw new ApiException(
					HttpStatus.CONFLICT,
					"ILLEGAL_TRANSITION",
					"Cannot transition from " + currentStatus + " to " + targetStatus);
		}

		if (targetStatus == OrderStatus.READY) {
			jdbc.sql("""
					INSERT INTO dispatch_jobs (order_id, status, run_at)
					VALUES (:orderId, 'PENDING', now())
					ON CONFLICT (order_id) DO NOTHING
					""")
					.param("orderId", orderId)
					.update();
		} else if (targetStatus == OrderStatus.DELIVERED) {
			if (row.riderId() != null) {
				releaseRiderCapacity(row.riderId());
			}
		} else if (targetStatus == OrderStatus.CANCELLED) {
			List<Long> expiredRiderIds = jdbc.sql("""
					UPDATE offers
					SET status = 'EXPIRED'
					WHERE order_id = :orderId AND status = 'PENDING'
					RETURNING rider_id
					""")
					.param("orderId", orderId)
					.query(Long.class)
					.list();
			for (Long expiredRiderId : expiredRiderIds) {
				releaseRiderCapacity(expiredRiderId);
			}
			if (row.riderId() != null) {
				jdbc.sql("""
						UPDATE offers
						SET status = 'CANCELLED'
						WHERE order_id = :orderId AND status = 'ACCEPTED'
						""")
						.param("orderId", orderId)
						.update();
				releaseRiderCapacity(row.riderId());
			}
		}

		OrderRow saved = updated.getFirst();
		recordStatusHistory(saved.id(), saved.status());
		eventPublisher.publishEvent(new OrderChangedEvent(
				saved.id(),
				saved.status(),
				saved.riderId(),
				saved.pickupLat(),
				saved.pickupLng(),
				saved.dropoffLat(),
				saved.dropoffLng()));

		return toResponse(saved);
	}

	private boolean canAccess(OrderRow row, Authentication authentication) {
		boolean isAdmin = authentication.getAuthorities().stream()
				.anyMatch(auth -> "ROLE_ADMIN".equals(auth.getAuthority()));
		if (isAdmin) {
			return true;
		}
		long userId = parseUserId(authentication);
		return userId == row.customerId()
				|| userId == row.restaurantId()
				|| (row.riderId() != null && userId == row.riderId());
	}

	private static long parseUserId(Authentication authentication) {
		try {
			return Long.parseLong(authentication.getName());
		} catch (NumberFormatException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid token subject");
		}
	}

	private static BigDecimal computeTotal(List<OrderItem> items) {
		BigDecimal total = BigDecimal.ZERO;
		for (OrderItem item : items) {
			total = total.add(item.price().multiply(BigDecimal.valueOf(item.qty())));
		}
		return total.setScale(2, RoundingMode.HALF_UP);
	}

	private String hashRequest(CreateOrderRequest request) {
		try {
			byte[] bytes = objectMapper.writeValueAsBytes(request);
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	private String toJson(List<OrderItem> items) {
		return objectMapper.writeValueAsString(items);
	}

	private void recordStatusHistory(long orderId, String status) {
		jdbc.sql("INSERT INTO order_status_history (order_id, status) VALUES (:orderId, :status)")
				.param("orderId", orderId)
				.param("status", status)
				.update();
	}

	private void releaseRiderCapacity(long riderId) {
		jdbc.sql("UPDATE riders SET load = GREATEST(0, load - 1) WHERE id = :id")
				.param("id", riderId)
				.update();
	}

	private OrderResponse toResponse(OrderRow row) {
		List<OrderItem> items = objectMapper.readValue(row.itemsJson(), ITEMS_TYPE);
		Location riderLocation = null;
		Long etaSeconds = null;
		if (row.riderId() != null) {
			Optional<GeoPoint> pointOpt = locationService.getLocation(row.riderId());
			if (pointOpt.isPresent()) {
				GeoPoint point = pointOpt.get();
				riderLocation = new Location(point.lat(), point.lng());
				etaSeconds = trackingService.etaForOrder(
						row.status(),
						point.lat(),
						point.lng(),
						row.pickupLat(),
						row.pickupLng(),
						row.dropoffLat(),
						row.dropoffLng());
			}
		}
		return new OrderResponse(
				row.id(),
				row.status(),
				row.total(),
				row.customerId(),
				row.restaurantId(),
				row.riderId(),
				new Location(row.pickupLat(), row.pickupLng()),
				new Location(row.dropoffLat(), row.dropoffLng()),
				items,
				riderLocation,
				etaSeconds);
	}

	private record RestaurantLocation(Double lat, Double lng) {
	}

	private record OrderRow(
			long id,
			String status,
			String paymentStatus,
			BigDecimal total,
			long customerId,
			long restaurantId,
			Long riderId,
			double pickupLat,
			double pickupLng,
			double dropoffLat,
			double dropoffLng,
			String itemsJson,
			String requestHash) {
	}
}
