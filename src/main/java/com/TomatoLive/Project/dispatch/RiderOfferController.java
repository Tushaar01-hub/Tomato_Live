package com.TomatoLive.Project.dispatch;

import com.TomatoLive.Project.common.error.ApiException;
import com.TomatoLive.Project.common.ratelimit.RateLimiter;
import com.TomatoLive.Project.dispatch.OfferService.AcceptOfferResponse;
import com.TomatoLive.Project.dispatch.OfferService.OffersResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
public class RiderOfferController {

	private final OfferService offerService;
	private final RateLimiter rateLimiter;

	public RiderOfferController(OfferService offerService, RateLimiter rateLimiter) {
		this.offerService = offerService;
		this.rateLimiter = rateLimiter;
	}

	@GetMapping("/{id}/offers")
	public OffersResponse listOffers(@PathVariable long id, Authentication authentication) {
		requireRiderOrAdmin(id, authentication);
		rateLimiter.checkRiderOffers(authentication);
		return offerService.listOffers(id);
	}

	@PostMapping("/{id}/offers/{offerId}/accept")
	public AcceptOfferResponse acceptOffer(
			@PathVariable long id,
			@PathVariable long offerId,
			Authentication authentication) {
		requireRiderOrAdmin(id, authentication);
		return offerService.acceptOffer(id, offerId);
	}

	private static void requireRiderOrAdmin(long riderId, Authentication authentication) {
		boolean isAdmin = authentication.getAuthorities().stream()
				.anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
		if (isAdmin) {
			return;
		}
		long userId;
		try {
			userId = Long.parseLong(authentication.getName());
		} catch (NumberFormatException ex) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid token subject");
		}
		if (userId != riderId) {
			throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
		}
	}
}
