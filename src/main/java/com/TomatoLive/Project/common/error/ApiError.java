package com.TomatoLive.Project.common.error;

import java.util.Map;

public record ApiError(String code, String message, Map<String, Object> details) {

	public ApiError {
		if (code == null || code.isBlank()) {
			throw new IllegalArgumentException("code is required");
		}
		if (message == null || message.isBlank()) {
			throw new IllegalArgumentException("message is required");
		}
		details = details == null || details.isEmpty() ? Map.of() : Map.copyOf(details);
	}
}
