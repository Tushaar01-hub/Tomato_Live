package com.TomatoLive.Project.support;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DelayClassifier {

	private final long paymentPendingMinutes;
	private final long restaurantSlowMinutes;
	private final long noRiderMinutes;
	private final int riderNotAcceptingExpiredOffers;
	private final long riderSlowMinutes;

	public DelayClassifier(
			@Value("${app.delay.payment-pending-minutes:5}") long paymentPendingMinutes,
			@Value("${app.delay.restaurant-slow-minutes:20}") long restaurantSlowMinutes,
			@Value("${app.delay.no-rider-minutes:2}") long noRiderMinutes,
			@Value("${app.delay.rider-not-accepting-expired-offers:2}") int riderNotAcceptingExpiredOffers,
			@Value("${app.delay.rider-slow-minutes:45}") long riderSlowMinutes) {
		this.paymentPendingMinutes = paymentPendingMinutes;
		this.restaurantSlowMinutes = restaurantSlowMinutes;
		this.noRiderMinutes = noRiderMinutes;
		this.riderNotAcceptingExpiredOffers = riderNotAcceptingExpiredOffers;
		this.riderSlowMinutes = riderSlowMinutes;
	}

	public DelayReason classify(
			String status,
			String paymentStatus,
			long minutesInStatus,
			Long riderId,
			int totalOffers,
			int expiredOffers) {
		if ("DELIVERED".equals(status) || "CANCELLED".equals(status)) {
			return DelayReason.NONE;
		}
		if ("PLACED".equals(status)
				&& "PENDING".equals(paymentStatus)
				&& minutesInStatus > paymentPendingMinutes) {
			return DelayReason.PAYMENT_PENDING;
		}
		if (("PLACED".equals(status) || "ACCEPTED".equals(status))
				&& minutesInStatus > restaurantSlowMinutes) {
			return DelayReason.RESTAURANT_SLOW;
		}
		if ("READY".equals(status)) {
			if (expiredOffers >= riderNotAcceptingExpiredOffers) {
				return DelayReason.RIDER_NOT_ACCEPTING;
			}
			if (riderId == null && minutesInStatus > noRiderMinutes && totalOffers == 0) {
				return DelayReason.NO_RIDER_AVAILABLE;
			}
		}
		if ("PICKED_UP".equals(status) && minutesInStatus > riderSlowMinutes) {
			return DelayReason.RIDER_SLOW;
		}
		return DelayReason.NONE;
	}
}
