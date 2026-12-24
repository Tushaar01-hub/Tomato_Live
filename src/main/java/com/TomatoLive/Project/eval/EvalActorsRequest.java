package com.TomatoLive.Project.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record EvalActorsRequest(
		@NotNull @Min(0) @Max(500) Integer riders,
		@NotNull @Min(0) @Max(500) Integer restaurants,
		@NotNull @Min(0) @Max(500) Integer customers,
		@NotNull @Valid Near near,
		@NotNull @Min(0) @JsonProperty("rider_capacity") Integer riderCapacity) {

	public record Near(
			@NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
			@NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lng) {
	}
}
