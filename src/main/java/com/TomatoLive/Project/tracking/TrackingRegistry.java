package com.TomatoLive.Project.tracking;

import com.TomatoLive.Project.common.error.ApiException;
import com.TomatoLive.Project.order.OrderChangedEvent;
import com.TomatoLive.Project.rider.RiderLocationService;
import com.TomatoLive.Project.rider.RiderLocationService.GeoPoint;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class TrackingRegistry {

	private static final long EMITTER_TIMEOUT_MS = 30 * 60 * 1000L;

	private final JdbcClient jdbc;
	private final RiderLocationService locationService;
	private final TrackingService trackingService;
	private final ConcurrentHashMap<Long, CopyOnWriteArrayList<TrackedEmitter>> emitters = new ConcurrentHashMap<>();

	public TrackingRegistry(
			JdbcClient jdbc,
			RiderLocationService locationService,
			TrackingService trackingService) {
		this.jdbc = jdbc;
		this.locationService = locationService;
		this.trackingService = trackingService;
	}

	public SseEmitter subscribe(long orderId, Authentication authentication) {
		OrderTrackRow row = jdbc.sql("""
				SELECT id, status, customer_id, restaurant_id, rider_id,
				       pickup_lat, pickup_lng, dropoff_lat, dropoff_lng
				FROM orders
				WHERE id = :id
				""")
				.param("id", orderId)
				.query(OrderTrackRow.class)
				.optional()
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Order not found"));

		if (!canAccess(row, authentication)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
		}

		TrackedOrderState state = new TrackedOrderState(
				row.status(),
				row.riderId(),
				row.pickupLat(),
				row.pickupLng(),
				row.dropoffLat(),
				row.dropoffLng());

		SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
		TrackedEmitter tracked = new TrackedEmitter(emitter, state);

		emitter.onCompletion(() -> removeEmitter(orderId, tracked));
		emitter.onTimeout(() -> {
			removeEmitter(orderId, tracked);
			emitter.complete();
		});
		emitter.onError(ex -> removeEmitter(orderId, tracked));

		emitters.computeIfAbsent(orderId, ignored -> new CopyOnWriteArrayList<>()).add(tracked);

		if (!sendEvent(orderId, tracked, "status", new StatusEvent(orderId, state.status()))) {
			return emitter;
		}
		if (state.riderId() != null && !isTerminal(state.status())) {
			sendRiderLocation(orderId, tracked, state);
		}
		if (isTerminal(state.status())) {
			removeEmitter(orderId, tracked);
			emitter.complete();
		}
		return emitter;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onOrderChanged(OrderChangedEvent event) {
		CopyOnWriteArrayList<TrackedEmitter> list = emitters.get(event.orderId());
		if (list == null || list.isEmpty()) {
			return;
		}
		TrackedOrderState newState = new TrackedOrderState(
				event.status(),
				event.riderId(),
				event.pickupLat(),
				event.pickupLng(),
				event.dropoffLat(),
				event.dropoffLng());

		StatusEvent payload = new StatusEvent(event.orderId(), event.status());
		for (TrackedEmitter tracked : list) {
			tracked.state = newState;
			if (!sendEvent(event.orderId(), tracked, "status", payload)) {
				continue;
			}
			if (isTerminal(event.status())) {
				removeEmitter(event.orderId(), tracked);
				tracked.emitter.complete();
			}
		}
	}

	@Scheduled(fixedDelay = 2000)
	public void pushLocations() {
		emitters.forEach((orderId, list) -> {
			for (TrackedEmitter tracked : list) {
				TrackedOrderState state = tracked.state;
				if (state.riderId() == null || isTerminal(state.status())) {
					continue;
				}
				sendRiderLocation(orderId, tracked, state);
			}
		});
	}

	@Scheduled(fixedDelay = 15000)
	public void sendHeartbeats() {
		emitters.forEach((orderId, list) -> {
			for (TrackedEmitter tracked : list) {
				try {
					tracked.emitter.send(SseEmitter.event().comment("keepalive"));
				} catch (IOException | IllegalStateException ex) {
					removeEmitter(orderId, tracked);
				}
			}
		});
	}

	private void sendRiderLocation(long orderId, TrackedEmitter tracked, TrackedOrderState state) {
		Optional<GeoPoint> pointOpt = locationService.getLocation(state.riderId());
		if (pointOpt.isEmpty()) {
			return;
		}
		GeoPoint point = pointOpt.get();
		Long eta = trackingService.etaForOrder(
				state.status(),
				point.lat(),
				point.lng(),
				state.pickupLat(),
				state.pickupLng(),
				state.dropoffLat(),
				state.dropoffLng());
		LocationEvent payload = new LocationEvent(orderId, state.riderId(), point.lat(), point.lng(), eta);
		sendEvent(orderId, tracked, "location", payload);
	}

	private boolean sendEvent(long orderId, TrackedEmitter tracked, String name, Object data) {
		try {
			tracked.emitter.send(SseEmitter.event().name(name).data(data));
			return true;
		} catch (IOException | IllegalStateException ex) {
			removeEmitter(orderId, tracked);
			return false;
		}
	}

	private void removeEmitter(long orderId, TrackedEmitter tracked) {
		List<TrackedEmitter> list = emitters.get(orderId);
		if (list != null) {
			list.remove(tracked);
			if (list.isEmpty()) {
				emitters.remove(orderId, list);
			}
		}
	}

	private static boolean isTerminal(String status) {
		return "DELIVERED".equals(status) || "CANCELLED".equals(status);
	}

	private static boolean canAccess(OrderTrackRow row, Authentication authentication) {
		boolean isAdmin = authentication.getAuthorities().stream()
				.anyMatch(auth -> "ROLE_ADMIN".equals(auth.getAuthority()));
		if (isAdmin) {
			return true;
		}
		long userId;
		try {
			userId = Long.parseLong(authentication.getName());
		} catch (NumberFormatException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid token subject");
		}
		return userId == row.customerId()
				|| userId == row.restaurantId()
				|| (row.riderId() != null && userId == row.riderId());
	}

	private static final class TrackedEmitter {
		final SseEmitter emitter;
		volatile TrackedOrderState state;

		TrackedEmitter(SseEmitter emitter, TrackedOrderState state) {
			this.emitter = emitter;
			this.state = state;
		}
	}

	private record TrackedOrderState(
			String status,
			Long riderId,
			double pickupLat,
			double pickupLng,
			double dropoffLat,
			double dropoffLng) {
	}

	private record OrderTrackRow(
			long id,
			String status,
			long customerId,
			long restaurantId,
			Long riderId,
			double pickupLat,
			double pickupLng,
			double dropoffLat,
			double dropoffLng) {
	}

	public record StatusEvent(
			@JsonProperty("order_id") long orderId,
			String status) {
	}

	public record LocationEvent(
			@JsonProperty("order_id") long orderId,
			@JsonProperty("rider_id") long riderId,
			double lat,
			double lng,
			@JsonProperty("eta_seconds") Long etaSeconds) {
	}
}
