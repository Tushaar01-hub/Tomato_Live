package com.TomatoLive.Project.dispatch;

import com.TomatoLive.Project.common.error.ApiException;
import com.TomatoLive.Project.order.OrderChangedEvent;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class OfferService {

	private final JdbcClient jdbc;
	private final ApplicationEventPublisher eventPublisher;

	public OfferService(JdbcClient jdbc, ApplicationEventPublisher eventPublisher) {
		this.jdbc = jdbc;
		this.eventPublisher = eventPublisher;
	}

	public OffersResponse listOffers(long riderId) {
		List<OfferItem> offers = jdbc.sql("""
				SELECT id AS offer_id, order_id
				FROM offers
				WHERE rider_id = :riderId
				  AND status = 'PENDING'
				  AND expires_at > now()
				ORDER BY id
				""")
				.param("riderId", riderId)
				.query(OfferItem.class)
				.list();
		return new OffersResponse(offers);
	}

	@Transactional(noRollbackFor = ApiException.class)
	public AcceptOfferResponse acceptOffer(long riderId, long offerId) {
		List<Long> orderIds = jdbc.sql("""
				UPDATE offers
				SET status = 'ACCEPTED'
				WHERE id = :offerId
				  AND rider_id = :riderId
				  AND status = 'PENDING'
				  AND expires_at > now()
				RETURNING order_id
				""")
				.param("offerId", offerId)
				.param("riderId", riderId)
				.query(Long.class)
				.list();

		if (orderIds.isEmpty()) {
			Integer exists = jdbc.sql("""
					SELECT COUNT(*)
					FROM offers
					WHERE id = :offerId AND rider_id = :riderId
					""")
					.param("offerId", offerId)
					.param("riderId", riderId)
					.query(Integer.class)
					.single();
			if (exists == 0) {
				throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Offer not found");
			}
			throw new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED_OR_TAKEN", "Offer is expired or already taken");
		}

		long orderId = orderIds.getFirst();
		List<AssignedOrderRow> updatedOrders = jdbc.sql("""
				UPDATE orders
				SET rider_id = :riderId
				WHERE id = :orderId AND rider_id IS NULL AND status = 'READY'
				RETURNING status, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng
				""")
				.param("riderId", riderId)
				.param("orderId", orderId)
				.query(AssignedOrderRow.class)
				.list();

		if (updatedOrders.isEmpty()) {
			jdbc.sql("UPDATE offers SET status = 'CANCELLED' WHERE id = :offerId")
					.param("offerId", offerId)
					.update();
			jdbc.sql("UPDATE riders SET load = GREATEST(0, load - 1) WHERE id = :riderId")
					.param("riderId", riderId)
					.update();
			throw new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED_OR_TAKEN", "Order is no longer available");
		}

		AssignedOrderRow assigned = updatedOrders.getFirst();
		eventPublisher.publishEvent(new OrderChangedEvent(
				orderId,
				assigned.status(),
				riderId,
				assigned.pickupLat(),
				assigned.pickupLng(),
				assigned.dropoffLat(),
				assigned.dropoffLng()));

		return new AcceptOfferResponse(offerId, orderId, "ACCEPTED");
	}

	private record AssignedOrderRow(
			String status,
			double pickupLat,
			double pickupLng,
			double dropoffLat,
			double dropoffLng) {
	}

	public record OffersResponse(List<OfferItem> offers) {
	}

	public record OfferItem(
			@JsonProperty("offer_id") long offerId,
			@JsonProperty("order_id") long orderId) {
	}

	public record AcceptOfferResponse(
			@JsonProperty("offer_id") long offerId,
			@JsonProperty("order_id") long orderId,
			String status) {
	}
}
