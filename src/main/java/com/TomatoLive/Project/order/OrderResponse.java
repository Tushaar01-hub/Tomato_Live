package com.TomatoLive.Project.order;

import com.TomatoLive.Project.order.CreateOrderRequest.Location;
import com.TomatoLive.Project.order.CreateOrderRequest.OrderItem;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

public record OrderResponse(
		long id,
		String status,
		BigDecimal total,
		@JsonProperty("customer_id") long customerId,
		@JsonProperty("restaurant_id") long restaurantId,
		@JsonProperty("rider_id") Long riderId,
		Location pickup,
		Location dropoff,
		List<OrderItem> items,
		@JsonProperty("rider_location") Location riderLocation,
		@JsonProperty("eta_seconds") Long etaSeconds) {
}
