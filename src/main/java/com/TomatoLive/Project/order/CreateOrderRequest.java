
package com.TomatoLive.Project.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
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

		@NotNull
		@Positive
		@JsonProperty("restaurant_id")
		@Schema(description = "Restaurant ID", example = "1533")
		Long restaurantId,

		@NotEmpty
		@Valid
		@Schema(description = "Items included in the order")
		List<OrderItem> items,

		@NotNull
		@Valid
		@Schema(description = "Customer delivery location")
		Location dropoff) {

	public record OrderItem(
			@NotBlank
			@Schema(example = "Paneer Tikka")
			String name,

			@NotNull
			@Min(1)
			@Schema(example = "2")
			Integer qty,

			@NotNull
			@DecimalMin("0.00")
			@Schema(example = "250.00")
			BigDecimal price) {
	}

	public record Location(
			@NotNull
			@DecimalMin("-85.05112878")
			@DecimalMax("85.05112878")
			@Schema(example = "28.5355")
			Double lat,

			@NotNull
			@DecimalMin("-180.0")
			@DecimalMax("180.0")
			@Schema(example = "77.3910")
			Double lng) {
	}
}
