package com.TomatoLive.Project.common.error;

import com.TomatoLive.Project.common.ratelimit.RateLimitExceededException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ApiError> handleApiException(ApiException ex) {
		return ResponseEntity.status(ex.getStatus())
				.body(new ApiError(ex.getCode(), ex.getMessage(), ex.getDetails()));
	}

	@ExceptionHandler(RateLimitExceededException.class)
	public ResponseEntity<ApiError> handleRateLimit(RateLimitExceededException ex) {
		return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
				.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
				.body(new ApiError(
						"RATE_LIMIT_EXCEEDED",
						ex.getMessage(),
						Map.of("retry_after_seconds", ex.getRetryAfterSeconds())));
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ApiError> handleConstraintViolation(ConstraintViolationException ex) {
		Map<String, List<String>> fields = new LinkedHashMap<>();
		for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
			addFieldError(fields, violation.getPropertyPath().toString(), violation.getMessage());
		}
		return ResponseEntity.badRequest().body(validationError(fields));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiError> handleUnexpected(Exception ex) {
		logger.error("Unhandled exception", ex);
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
				.body(new ApiError("INTERNAL_ERROR", "Something went wrong", Map.of()));
	}

	@Override
	protected ResponseEntity<Object> handleExceptionInternal(
			Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		if (status.is5xxServerError()) {
			logger.error("Request failed", ex);
		}
		return super.handleExceptionInternal(ex, toError(ex, status), headers, status, request);
	}

	private ApiError toError(Exception ex, HttpStatusCode status) {
		if (ex instanceof MethodArgumentNotValidException invalid) {
			Map<String, List<String>> fields = new LinkedHashMap<>();
			invalid.getBindingResult().getFieldErrors()
					.forEach(error -> addFieldError(fields, error.getField(), error.getDefaultMessage()));
			invalid.getBindingResult().getGlobalErrors()
					.forEach(error -> addFieldError(fields, error.getObjectName(), error.getDefaultMessage()));
			return validationError(fields);
		}
		if (ex instanceof HandlerMethodValidationException invalid) {
			Map<String, List<String>> fields = new LinkedHashMap<>();
			invalid.getParameterValidationResults().forEach(result -> {
				String name = result.getMethodParameter().getParameterName();
				if (name == null) {
					name = "arg" + result.getMethodParameter().getParameterIndex();
				}
				String field = name;
				result.getResolvableErrors().forEach(error -> addFieldError(fields, field, error.getDefaultMessage()));
			});
			return validationError(fields);
		}
		if (ex instanceof MissingRequestHeaderException missing) {
			return new ApiError("BAD_REQUEST", "Required header '" + missing.getHeaderName() + "' is missing",
					Map.of("header", missing.getHeaderName()));
		}
		if (ex instanceof MissingServletRequestParameterException missing) {
			return new ApiError("BAD_REQUEST", "Required parameter '" + missing.getParameterName() + "' is missing",
					Map.of("parameter", missing.getParameterName()));
		}
		if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
			return new ApiError("BAD_REQUEST", "Invalid value for '" + mismatch.getName() + "'",
					Map.of("parameter", mismatch.getName()));
		}
		if (ex instanceof HttpMessageNotReadableException) {
			return new ApiError("BAD_REQUEST", "Request body could not be read", Map.of());
		}
		if (ex instanceof HttpRequestMethodNotSupportedException) {
			return new ApiError("METHOD_NOT_ALLOWED", "Method not allowed", Map.of());
		}
		if (status.value() == HttpStatus.NOT_FOUND.value()) {
			return new ApiError("NOT_FOUND", "Not found", Map.of());
		}
		if (status.is4xxClientError()) {
			return new ApiError(codeFor(status), "Invalid request", Map.of());
		}
		return new ApiError("INTERNAL_ERROR", "Something went wrong", Map.of());
	}

	private static ApiError validationError(Map<String, List<String>> fields) {
		Map<String, Object> frozen = new LinkedHashMap<>();
		fields.forEach((name, messages) -> frozen.put(name, List.copyOf(messages)));
		return new ApiError("VALIDATION_ERROR", "Invalid request", Map.of("fields", Map.copyOf(frozen)));
	}

	private static void addFieldError(Map<String, List<String>> fields, String field, String message) {
		fields.computeIfAbsent(field, ignored -> new ArrayList<>())
				.add(message == null || message.isBlank() ? "invalid" : message);
	}

	private static String codeFor(HttpStatusCode status) {
		return switch (status.value()) {
			case 401 -> "UNAUTHORIZED";
			case 403 -> "FORBIDDEN";
			case 409 -> "CONFLICT";
			case 415 -> "UNSUPPORTED_MEDIA_TYPE";
			default -> "BAD_REQUEST";
		};
	}
}
