
package com.TomatoLive.Project.order;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record UpdateOrderStatusRequest(

        @NotNull
        @Schema(example = "ACCEPTED")
        OrderStatus status) {
}
