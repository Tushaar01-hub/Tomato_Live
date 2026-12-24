package com.TomatoLive.Project.order;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

	private final OrderService orderService;

	public OrderController(OrderService orderService) {
		this.orderService = orderService;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public OrderResponse createOrder(
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody CreateOrderRequest request,
			Authentication authentication) {
		return orderService.createOrder(authentication, idempotencyKey, request);
	}

	@GetMapping("/{id}")
	public OrderResponse getOrder(@PathVariable long id, Authentication authentication) {
		return orderService.getOrder(id, authentication);
	}

	@PostMapping("/{id}/status")
	public OrderResponse updateStatus(
			@PathVariable long id,
			@Valid @RequestBody UpdateOrderStatusRequest request,
			Authentication authentication) {
		return orderService.updateStatus(id, request.status(), authentication);
	}
}
