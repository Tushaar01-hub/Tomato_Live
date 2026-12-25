package com.TomatoLive.Project.dispatch;

import com.TomatoLive.Project.common.error.ApiException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class OfferService {

	private final JdbcClient jdbc;

	public OfferService(JdbcClient jdbc) {
		this.jdbc = jdbc;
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
		int updatedOrder = jdbc.sql("""
				UPDATE orders
				SET rider_id = :riderId
				WHERE id = :orderId AND rider_id IS NULL AND status = 'READY'
				""")
				.param("riderId", riderId)
				.param("orderId", orderId)
				.update();

		if (updatedOrder == 0) {
			jdbc.sql("UPDATE offers SET status = 'CANCELLED' WHERE id = :offerId")
					.param("offerId", offerId)
					.update();
			jdbc.sql("UPDATE riders SET load = GREATEST(0, load - 1) WHERE id = :riderId")
					.param("riderId", riderId)
					.update();
			throw new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED_OR_TAKEN", "Order is no longer available");
		}

		return new AcceptOfferResponse(offerId, orderId, "ACCEPTED");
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
