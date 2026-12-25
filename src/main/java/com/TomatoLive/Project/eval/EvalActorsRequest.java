
package com.TomatoLive.Project.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record EvalActorsRequest(

		@NotNull @Min(0) @Max(500)
		@Schema(example = "1")
		Integer riders,

		@NotNull @Min(0) @Max(500)
		@Schema(example = "1")
		Integer restaurants,

		@NotNull @Min(0) @Max(500)
		@Schema(example = "1")
		Integer customers,

		@NotNull @Valid
		@Schema(description = "Reference coordinates for creating nearby test actors")
		Near near,

		@NotNull @Positive
		@Min(1)
		@JsonProperty("rider_capacity")
		@Schema(example = "5")
		Integer riderCapacity) {

	public record Near(

			@NotNull
			@DecimalMin("-85.05112878")
			@DecimalMax("85.05112878")
			@Schema(example = "28.6139")
			Double lat,

			@NotNull
			@DecimalMin("-180.0")
			@DecimalMax("180.0")
			@Schema(example = "77.2090")
			Double lng) {
	}
}
