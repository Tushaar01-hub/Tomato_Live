
package com.TomatoLive.Project.rider;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public record RiderLocationRequest(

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
