package com.TomatoLive.Project.common.error;

import org.springframework.http.HttpStatusCode;

import java.util.Map;

public class ApiException extends RuntimeException {

	private final HttpStatusCode status;
	private final String code;
	private final Map<String, Object> details;

	public ApiException(HttpStatusCode status, String code, String message) {
		this(status, code, message, Map.of());
	}

	public ApiException(HttpStatusCode status, String code, String message, Map<String, Object> details) {
		super(message);
		if (status == null) {
			throw new IllegalArgumentException("status is required");
		}
		this.status = status;
		this.code = code;
		this.details = details == null || details.isEmpty() ? Map.of() : Map.copyOf(details);
	}

	public HttpStatusCode getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}

	public Map<String, Object> getDetails() {
		return details;
	}
}
