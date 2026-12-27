package com.TomatoLive.Project.support;

import com.TomatoLive.Project.common.error.ApiException;
import com.TomatoLive.Project.common.ratelimit.RateLimiter;
import com.TomatoLive.Project.support.LlmClient.LlmReply;
import com.TomatoLive.Project.support.LlmClient.LlmTurn;
import com.TomatoLive.Project.support.LlmClient.ToolCall;
import com.TomatoLive.Project.support.LlmClient.ToolSpec;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SupportService {

	private static final Logger log = LoggerFactory.getLogger(SupportService.class);
	private static final int MAX_TOOL_ROUNDS = 4;
	private static final String SYSTEM_PROMPT =
			"Answer only from tool results. If a tool returns no data or an unknown value, "
					+ "say you do not know. Never guess a status, time or reason. Keep it to 2-3 sentences.";

	private static final List<ToolSpec> TOOL_SPECS = List.of(
			toolSpec("get_order_status", "Get order status, payment status, total, created time, and last status change time."),
			toolSpec("get_rider_info", "Get whether a rider is assigned, online, their coordinates, and ETA in seconds."),
			toolSpec("get_delay_facts", "Get minutes in current status, expired offers count, dispatch retry state, and delay reason.")
	);

	private final JdbcClient jdbc;
	private final SupportTools supportTools;
	private final LlmClient llmClient;
	private final RateLimiter rateLimiter;

	public SupportService(
			JdbcClient jdbc,
			SupportTools supportTools,
			LlmClient llmClient,
			RateLimiter rateLimiter) {
		this.jdbc = jdbc;
		this.supportTools = supportTools;
		this.llmClient = llmClient;
		this.rateLimiter = rateLimiter;
	}

	public SupportAskResponse ask(SupportAskRequest request, Authentication authentication) {
		boolean isAdmin = isAdmin(authentication);
		long callerId = parseUserId(authentication);

		Long orderId = request.orderId();
		if (orderId == null) {
			if (isAdmin) {
				throw new ApiException(
						HttpStatus.BAD_REQUEST,
						"VALIDATION_ERROR",
						"Invalid request",
						Map.of("fields", Map.of("order_id", List.of("required for admin"))));
			}
			List<Long> recent = jdbc.sql(
							"SELECT id FROM orders WHERE customer_id = :customerId ORDER BY id DESC LIMIT 1")
					.param("customerId", callerId)
					.query(Long.class)
					.list();
			if (recent.isEmpty()) {
				return new SupportAskResponse("You have no orders yet.", null, null, null, List.of());
			}
			orderId = recent.getFirst();
		} else {
			Long customerId = jdbc.sql("SELECT customer_id FROM orders WHERE id = :id")
					.param("id", orderId)
					.query(Long.class)
					.optional()
					.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Order not found"));
			if (!isAdmin && customerId != callerId) {
				throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission");
			}
		}

		rateLimiter.checkSupportAsk(authentication);

		Map<String, Object> statusFacts = supportTools.getOrderStatus(orderId);
		Map<String, Object> delayFacts = supportTools.getDelayFacts(orderId);
		String realStatus = String.valueOf(statusFacts.get("status"));
		String realDelayReason = String.valueOf(delayFacts.get("delay_reason"));

		Set<String> toolsUsed = new LinkedHashSet<>();
		String answer = tryLlmAnswer(orderId, request.question(), toolsUsed);
		if (answer == null || answer.isBlank()) {
			Map<String, Object> riderInfo = supportTools.getRiderInfo(orderId);
			toolsUsed.add("get_order_status");
			toolsUsed.add("get_delay_facts");
			toolsUsed.add("get_rider_info");
			answer = buildFallbackAnswer(realStatus, realDelayReason, riderInfo);
		}

		return new SupportAskResponse(answer, orderId, realStatus, realDelayReason, List.copyOf(toolsUsed));
	}

	private String tryLlmAnswer(long orderId, String question, Set<String> toolsUsed) {
		if (!llmClient.isAvailable()) {
			return null;
		}
		try {
			List<LlmTurn> conversation = new ArrayList<>();
			conversation.add(LlmTurn.user("Order ID: " + orderId + "\nQuestion: " + question));

			for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
				LlmReply reply = llmClient.chat(SYSTEM_PROMPT, conversation, TOOL_SPECS);
				if (!reply.hasToolCalls()) {
					return reply.text();
				}
				conversation.add(LlmTurn.assistantToolCalls(reply.toolCalls()));
				for (ToolCall call : reply.toolCalls()) {
					toolsUsed.add(call.name());
					Map<String, Object> result = executeTool(call.name(), orderId);
					conversation.add(LlmTurn.toolResponse(call.name(), result));
				}
			}
			return null;
		} catch (RestClientResponseException ex) {
			log.warn("LLM call failed: status={}, response={}",
					ex.getStatusCode().value(), ex.getResponseBodyAsString());
			return null;
		} catch (Exception ex) {
			log.warn("LLM call failed: exception={}", ex.getClass().getSimpleName());
			return null;
		}
	}

	private Map<String, Object> executeTool(String toolName, long orderId) {
		return switch (toolName) {
			case "get_order_status" -> supportTools.getOrderStatus(orderId);
			case "get_rider_info" -> supportTools.getRiderInfo(orderId);
			case "get_delay_facts" -> supportTools.getDelayFacts(orderId);
			default -> Map.of("error", "Unknown tool: " + toolName);
		};
	}

	private static String buildFallbackAnswer(String status, String delayReason, Map<String, Object> riderInfo) {
		String reasonSentence = switch (delayReason) {
			case "PAYMENT_PENDING" -> "Payment is still pending.";
			case "RESTAURANT_SLOW" -> "The restaurant is taking longer than usual.";
			case "NO_RIDER_AVAILABLE" -> "No rider is available nearby yet.";
			case "RIDER_NOT_ACCEPTING" -> "Riders have not accepted the offer yet.";
			case "RIDER_SLOW" -> "Delivery is taking longer than usual.";
			default -> "No unusual delay detected.";
		};
		Object etaObj = riderInfo.get("eta_seconds");
		if (etaObj instanceof Number eta) {
			long minutes = Math.max(1L, (eta.longValue() + 59) / 60);
			return "Your order is " + status + ". " + reasonSentence + " Rider ETA: " + minutes + " minutes.";
		}
		return "Your order is " + status + ". " + reasonSentence;
	}

	private static ToolSpec toolSpec(String name, String description) {
		return new ToolSpec(
				name,
				description,
				Map.of(
						"type", "object",
						"properties", Map.of("order_id", Map.of("type", "integer")),
						"required", List.of("order_id")));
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

	public record SupportAskRequest(
			@JsonProperty("order_id") Long orderId,
			@NotBlank String question) {
	}

	public record SupportAskResponse(
			String answer,
			@JsonProperty("order_id") Long orderId,
			String status,
			@JsonProperty("delay_reason") String delayReason,
			@JsonProperty("tools_used") List<String> toolsUsed) {
	}
}
