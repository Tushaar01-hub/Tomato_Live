package com.TomatoLive.Project.common.ratelimit;

import com.TomatoLive.Project.common.error.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class RateLimiter {

	private static final long WINDOW_SECONDS = 60L;

	// Fixed-window counter: simple and atomic via INCR+EXPIRE, though up to 2x limit
	// can occur in a brief burst spanning two adjacent minute boundaries.
	private static final DefaultRedisScript<Long> FIXED_WINDOW_SCRIPT = new DefaultRedisScript<>(
			"""
			local count = redis.call('INCR', KEYS[1])
			if count == 1 then
			  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
			end
			return count
			""",
			Long.class);

	private final StringRedisTemplate redis;
	private final int supportAskLimit;
	private final int riderOffersLimit;
	private final int riderLocationLimit;

	public RateLimiter(
			StringRedisTemplate redis,
			@Value("${app.rate-limit.support-ask-per-minute:10}") int supportAskLimit,
			@Value("${app.rate-limit.rider-offers-per-minute:30}") int riderOffersLimit,
			@Value("${app.rate-limit.rider-location-per-minute:60}") int riderLocationLimit) {
		this.redis = redis;
		this.supportAskLimit = requirePositive(supportAskLimit, "app.rate-limit.support-ask-per-minute");
		this.riderOffersLimit = requirePositive(riderOffersLimit, "app.rate-limit.rider-offers-per-minute");
		this.riderLocationLimit = requirePositive(riderLocationLimit, "app.rate-limit.rider-location-per-minute");
	}

	public void checkSupportAsk(Authentication authentication) {
		consume("support-ask", actorKey(authentication), supportAskLimit);
	}

	public void checkRiderOffers(Authentication authentication) {
		consume("rider-offers", actorKey(authentication), riderOffersLimit);
	}

	public void checkRiderLocation(Authentication authentication) {
		consume("rider-location", actorKey(authentication), riderLocationLimit);
	}

	private void consume(String bucket, String actorKey, int limit) {
		long nowSeconds = Instant.now().getEpochSecond();
		long window = nowSeconds / WINDOW_SECONDS;
		long retryAfter = Math.max(1L, WINDOW_SECONDS - (nowSeconds % WINDOW_SECONDS));
		String key = "ratelimit:" + bucket + ":" + actorKey + ":" + window;

		// Fail closed: if Redis is unavailable or returns null, reject rather than bypassing limits.
		Long count;
		try {
			count = redis.execute(FIXED_WINDOW_SCRIPT, List.of(key), String.valueOf(WINDOW_SECONDS));
		} catch (RuntimeException ex) {
			throw new ApiException(
					HttpStatus.SERVICE_UNAVAILABLE,
					"RATE_LIMITER_UNAVAILABLE",
					"Rate limiter is temporarily unavailable");
		}
		if (count == null) {
			throw new ApiException(
					HttpStatus.SERVICE_UNAVAILABLE,
					"RATE_LIMITER_UNAVAILABLE",
					"Rate limiter is temporarily unavailable");
		}
		if (count > limit) {
			throw new RateLimitExceededException(retryAfter);
		}
	}

	private static String actorKey(Authentication authentication) {
		if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
		}
		// Prefix admin vs. regular users so an externally minted ADMIN sub never collides with users.id.
		boolean isAdmin = authentication.getAuthorities().stream()
				.anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
		return (isAdmin ? "admin:" : "user:") + authentication.getName();
	}

	private static int requirePositive(int value, String propertyName) {
		if (value <= 0) {
			throw new IllegalArgumentException(propertyName + " must be positive, got: " + value);
		}
		return value;
	}
}
