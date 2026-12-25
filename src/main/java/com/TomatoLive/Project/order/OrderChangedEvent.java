package com.TomatoLive.Project.order;

public record OrderChangedEvent(
		long orderId,
		String status,
		Long riderId,
		double pickupLat,
		double pickupLng,
		double dropoffLat,
		double dropoffLng) {
}
