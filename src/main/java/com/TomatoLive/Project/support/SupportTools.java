package com.TomatoLive.Project.support;

import com.TomatoLive.Project.rider.RiderLocationService;
import com.TomatoLive.Project.rider.RiderLocationService.GeoPoint;
import com.TomatoLive.Project.tracking.TrackingService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class SupportTools {

	private final JdbcClient jdbc;
	private final RiderLocationService locationService;
	private final TrackingService trackingService;
	private final DelayClassifier delayClassifier;

	public SupportTools(
			JdbcClient jdbc,
			RiderLocationService locationService,
			TrackingService trackingService,
			DelayClassifier delayClassifier) {
		this.jdbc = jdbc;
		this.locationService = locationService;
		this.trackingService = trackingService;
		this.delayClassifier = delayClassifier;
	}

	public Map<String, Object> getOrderStatus(long orderId) {
		OrderStatusSnapshot row = jdbc.sql("""
				SELECT o.status,
				       o.payment_status,
				       o.total,
				       o.created_at,
				       COALESCE(
				           (SELECT MAX(h.at) FROM order_status_history h WHERE h.order_id = o.id AND h.status = o.status),
				           o.created_at
				       ) AS status_entered_at
				FROM orders o
				WHERE o.id = :orderId
				""")
				.param("orderId", orderId)
				.query(OrderStatusSnapshot.class)
				.single();

		Map<String, Object> result = new LinkedHashMap<>();
		result.put("order_id", orderId);
		result.put("status", row.status());
		result.put("payment_status", row.paymentStatus());
		result.put("total", row.total());
		result.put("created_at", row.createdAt().toString());
		result.put("last_status_change_at", row.statusEnteredAt().toString());
		return result;
	}

	public Map<String, Object> getRiderInfo(long orderId) {
		OrderTrackingSnapshot row = jdbc.sql("""
				SELECT status, rider_id, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng
				FROM orders
				WHERE id = :orderId
				""")
				.param("orderId", orderId)
				.query(OrderTrackingSnapshot.class)
				.single();

		Map<String, Object> result = new LinkedHashMap<>();
		result.put("order_id", orderId);
		if (row.riderId() == null) {
			result.put("rider_assigned", false);
			result.put("rider_online", false);
			result.put("rider_location", null);
			result.put("eta_seconds", null);
			return result;
		}

		Optional<GeoPoint> pointOpt = locationService.getLocation(row.riderId());
		result.put("rider_assigned", true);
		result.put("rider_id", row.riderId());
		result.put("rider_online", pointOpt.isPresent());
		if (pointOpt.isPresent()) {
			GeoPoint point = pointOpt.get();
			result.put("rider_location", Map.of("lat", point.lat(), "lng", point.lng()));
			result.put("eta_seconds", trackingService.etaForOrder(
					row.status(),
					point.lat(),
					point.lng(),
					row.pickupLat(),
					row.pickupLng(),
					row.dropoffLat(),
					row.dropoffLng()));
		} else {
			result.put("rider_location", null);
			result.put("eta_seconds", null);
		}
		return result;
	}

	public Map<String, Object> getDelayFacts(long orderId) {
		DelayFactSnapshot row = jdbc.sql("""
				SELECT o.status,
				       o.payment_status,
				       o.rider_id,
				       COALESCE(
				           (SELECT MAX(h.at) FROM order_status_history h WHERE h.order_id = o.id AND h.status = o.status),
				           o.created_at
				       ) AS status_entered_at,
				       (SELECT COUNT(*) FROM offers f WHERE f.order_id = o.id) AS total_offers,
				       (SELECT COUNT(*) FROM offers f WHERE f.order_id = o.id AND f.status = 'EXPIRED') AS expired_offers,
				       EXISTS (
				           SELECT 1 FROM dispatch_jobs dj WHERE dj.order_id = o.id AND dj.status = 'PENDING'
				       ) AS dispatch_retrying
				FROM orders o
				WHERE o.id = :orderId
				""")
				.param("orderId", orderId)
				.query(DelayFactSnapshot.class)
				.single();

		long minutesInStatus = Math.max(0L, Duration.between(row.statusEnteredAt(), OffsetDateTime.now()).toMinutes());
		DelayReason reason = delayClassifier.classify(
				row.status(),
				row.paymentStatus(),
				minutesInStatus,
				row.riderId(),
				row.totalOffers(),
				row.expiredOffers());

		Map<String, Object> result = new LinkedHashMap<>();
		result.put("order_id", orderId);
		result.put("minutes_in_status", minutesInStatus);
		result.put("expired_offers", row.expiredOffers());
		result.put("dispatch_retrying", row.dispatchRetrying());
		result.put("delay_reason", reason.name());
		return result;
	}

	public List<ActiveOrderDelay> classifyAllNonFinalOrders() {
		List<DelayFactSnapshotWithId> rows = jdbc.sql("""
				SELECT o.id,
				       o.status,
				       o.payment_status,
				       o.rider_id,
				       COALESCE(
				           (SELECT MAX(h.at) FROM order_status_history h WHERE h.order_id = o.id AND h.status = o.status),
				           o.created_at
				       ) AS status_entered_at,
				       (SELECT COUNT(*) FROM offers f WHERE f.order_id = o.id) AS total_offers,
				       (SELECT COUNT(*) FROM offers f WHERE f.order_id = o.id AND f.status = 'EXPIRED') AS expired_offers
				FROM orders o
				WHERE o.status NOT IN ('DELIVERED', 'CANCELLED')
				ORDER BY o.id
				""")
				.query(DelayFactSnapshotWithId.class)
				.list();

		OffsetDateTime now = OffsetDateTime.now();
		return rows.stream()
				.map(row -> {
					long minutes = Math.max(0L, Duration.between(row.statusEnteredAt(), now).toMinutes());
					DelayReason reason = delayClassifier.classify(
							row.status(),
							row.paymentStatus(),
							minutes,
							row.riderId(),
							row.totalOffers(),
							row.expiredOffers());
					return new ActiveOrderDelay(row.id(), reason);
				})
				.toList();
	}

	public record ActiveOrderDelay(long orderId, DelayReason reason) {
	}

	private record OrderStatusSnapshot(
			String status,
			String paymentStatus,
			BigDecimal total,
			OffsetDateTime createdAt,
			OffsetDateTime statusEnteredAt) {
	}

	private record OrderTrackingSnapshot(
			String status,
			Long riderId,
			double pickupLat,
			double pickupLng,
			double dropoffLat,
			double dropoffLng) {
	}

	private record DelayFactSnapshot(
			String status,
			String paymentStatus,
			Long riderId,
			OffsetDateTime statusEnteredAt,
			int totalOffers,
			int expiredOffers,
			boolean dispatchRetrying) {
	}

	private record DelayFactSnapshotWithId(
			long id,
			String status,
			String paymentStatus,
			Long riderId,
			OffsetDateTime statusEnteredAt,
			int totalOffers,
			int expiredOffers) {
	}
}
