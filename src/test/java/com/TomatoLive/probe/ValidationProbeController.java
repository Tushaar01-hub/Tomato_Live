package com.TomatoLive.probe;

import com.TomatoLive.Project.common.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;

import java.util.Map;

@Validated
@RestController
public class ValidationProbeController {

	@PostMapping("/api/probe")
	public Map<String, Boolean> create(
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody ProbeBody body) {
		return Map.of("ok", true);
	}

	@GetMapping("/api/probe/{id}")
	public Map<String, Long> byId(@PathVariable @Min(1) long id) {
		return Map.of("id", id);
	}

	@GetMapping("/api/probe/boom")
	public void boom() {
		throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Already processed");
	}

	@GetMapping("/api/probe/crash")
	public void crash() {
		throw new IllegalStateException("secret database password");
	}

	public record ProbeBody(@NotNull @Positive Integer total) {
	}
}
