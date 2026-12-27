package com.TomatoLive.Project.rider;

import com.TomatoLive.Project.common.error.ApiException;
import com.TomatoLive.Project.common.ratelimit.RateLimiter;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
public class RiderLocationController {

	private final RiderLocationService locationService;
	private final RateLimiter rateLimiter;

	public RiderLocationController(RiderLocationService locationService, RateLimiter rateLimiter) {
		this.locationService = locationService;
		this.rateLimiter = rateLimiter;
	}

	@PostMapping("/{id}/location")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void updateLocation(
			@PathVariable long id,
			@Valid @RequestBody RiderLocationRequest request,
			Authentication authentication) {
		if (!isAdmin(authentication) && parseUserId(authentication) != id) {
			throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
		}
		rateLimiter.checkRiderLocation(authentication);
		locationService.recordLocation(id, request.lat(), request.lng());
	}

	private static boolean isAdmin(Authentication authentication) {
		return authentication.getAuthorities().stream()
				.anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
	}

	private static long parseUserId(Authentication authentication) {
		try {
			return Long.parseLong(authentication.getName());
		} catch (NumberFormatException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid token subject");
		}
	}
}
