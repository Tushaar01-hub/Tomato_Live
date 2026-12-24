package com.TomatoLive.Project.order;

import com.TomatoLive.Project.common.error.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;

import java.util.Map;
import java.util.Set;

final class OrderStateMachine {

	enum ActorType {
		CUSTOMER, RESTAURANT, RIDER, ADMIN
	}

	private record Transition(OrderStatus from, OrderStatus to) {
	}

	private static final Map<Transition, Set<ActorType>> ALLOWED = Map.of(
			new Transition(OrderStatus.PLACED, OrderStatus.ACCEPTED), Set.of(ActorType.RESTAURANT, ActorType.ADMIN),
			new Transition(OrderStatus.ACCEPTED, OrderStatus.READY), Set.of(ActorType.RESTAURANT, ActorType.ADMIN),
			new Transition(OrderStatus.READY, OrderStatus.PICKED_UP), Set.of(ActorType.RIDER, ActorType.ADMIN),
			new Transition(OrderStatus.PICKED_UP, OrderStatus.DELIVERED), Set.of(ActorType.RIDER, ActorType.ADMIN),
			new Transition(OrderStatus.PLACED, OrderStatus.CANCELLED), Set.of(ActorType.CUSTOMER, ActorType.ADMIN),
			new Transition(OrderStatus.ACCEPTED, OrderStatus.CANCELLED), Set.of(ActorType.CUSTOMER, ActorType.ADMIN),
			new Transition(OrderStatus.READY, OrderStatus.CANCELLED), Set.of(ActorType.ADMIN)
	);

	private OrderStateMachine() {
	}

	static void validate(
			OrderStatus from,
			OrderStatus to,
			String paymentStatus,
			long customerId,
			long restaurantId,
			Long riderId,
			Authentication authentication) {
		Set<ActorType> allowedActors = ALLOWED.get(new Transition(from, to));
		if (allowedActors == null) {
			throw new ApiException(
					HttpStatus.CONFLICT,
					"ILLEGAL_TRANSITION",
					"Cannot transition from " + from + " to " + to);
		}
		if (!isAuthorized(allowedActors, customerId, restaurantId, riderId, authentication)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
		}
		if (from == OrderStatus.PLACED && to == OrderStatus.ACCEPTED && !"PAID".equals(paymentStatus)) {
			throw new ApiException(
					HttpStatus.CONFLICT,
					"PAYMENT_REQUIRED",
					"Order payment has not succeeded");
		}
	}

	private static boolean isAuthorized(
			Set<ActorType> allowedActors,
			long customerId,
			long restaurantId,
			Long riderId,
			Authentication authentication) {
		if (allowedActors.contains(ActorType.ADMIN) && hasRole(authentication, "ROLE_ADMIN")) {
			return true;
		}
		long userId = parseUserId(authentication);
		if (allowedActors.contains(ActorType.CUSTOMER)
				&& hasRole(authentication, "ROLE_CUSTOMER")
				&& userId == customerId) {
			return true;
		}
		if (allowedActors.contains(ActorType.RESTAURANT)
				&& hasRole(authentication, "ROLE_RESTAURANT")
				&& userId == restaurantId) {
			return true;
		}
		return allowedActors.contains(ActorType.RIDER)
				&& hasRole(authentication, "ROLE_RIDER")
				&& riderId != null
				&& userId == riderId;
	}

	private static boolean hasRole(Authentication authentication, String role) {
		return authentication.getAuthorities().stream()
				.anyMatch(authority -> role.equals(authority.getAuthority()));
	}

	private static long parseUserId(Authentication authentication) {
		try {
			return Long.parseLong(authentication.getName());
		} catch (NumberFormatException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid token subject");
		}
	}
}
