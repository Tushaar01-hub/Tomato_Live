package com.TomatoLive.Project.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.List;

public record CreateOrderRequest(
		@NotNull @Positive @JsonProperty("restaurant_id") Long restaurantId,
		@NotEmpty @Valid List<OrderItem> items,
		@NotNull @Valid Location dropoff) {

	public record OrderItem(
			@NotBlank String name,
			@NotNull @Min(1) Integer qty,
			@NotNull @DecimalMin("0.00") BigDecimal price) {
	}

	public record Location(
			@NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
			@NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng) {
	}
}
