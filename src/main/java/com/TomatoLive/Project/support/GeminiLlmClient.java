package com.TomatoLive.Project.support;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
@Component
public class GeminiLlmClient implements LlmClient {

	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};
	private static final Logger log =
			LoggerFactory.getLogger(GeminiLlmClient.class);

	private final RestClient restClient;
	private final ObjectMapper objectMapper;
	private final String provider;
	private final String apiKey;
	private final String model;
	private final boolean enabled;

	public GeminiLlmClient(
			ObjectMapper objectMapper,
			@Value("${app.llm.provider:gemini}") String provider,
			@Value("${app.llm.api-key:}") String apiKey,
			@Value("${app.llm.model:}") String model,
			@Value("${app.llm.enabled:true}") boolean enabled) {
		this.objectMapper = objectMapper;
		this.provider = provider;
		this.apiKey = apiKey;
		this.model = model;
		this.enabled = enabled;

		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(TIMEOUT);
		this.restClient = RestClient.builder()
				.baseUrl("https://generativelanguage.googleapis.com")
				.requestFactory(requestFactory)
				.build();
	}

	@Override
	public boolean isAvailable() {
		return enabled
				&& "gemini".equalsIgnoreCase(provider)
				&& !apiKey.isBlank()
				&& !model.isBlank();
	}

	@Override
	public LlmReply chat(String systemPrompt, List<LlmTurn> conversation, List<ToolSpec> tools) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))));
		body.put("contents", toContents(conversation));
		body.put("tools", List.of(Map.of("functionDeclarations", toFunctionDeclarations(tools))));

		String responseJson = restClient.post()
				.uri("/v1beta/models/{model}:generateContent", model)
				.header("x-goog-api-key", apiKey)
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				.body(String.class);

		return parseReply(responseJson);
	}

	private static List<Map<String, Object>> toContents(List<LlmTurn> conversation) {
		List<Map<String, Object>> contents = new ArrayList<>();
		for (LlmTurn turn : conversation) {
			if ("user".equals(turn.role())) {
				contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", turn.text()))));
			} else if ("model".equals(turn.role())) {
				List<Map<String, Object>> parts = new ArrayList<>();
				for (ToolCall call : turn.toolCalls()) {
					Map<String, Object> functionCall = new LinkedHashMap<>();
					functionCall.put("name", call.name());
					functionCall.put("args", call.arguments());

					Map<String, Object> part = new LinkedHashMap<>();
					part.put("functionCall", functionCall);

					if (call.thoughtSignature() != null && !call.thoughtSignature().isBlank()) {
						part.put("thoughtSignature", call.thoughtSignature());
					}

					parts.add(part);
				}
				contents.add(Map.of("role", "model", "parts", parts));
			} else if ("tool".equals(turn.role()) && turn.toolResult() != null) {
				contents.add(Map.of(
						"role", "user",
						"parts", List.of(Map.of(
								"functionResponse",
								Map.of(
										"name", turn.toolResult().name(),
										"response", Map.of("result", turn.toolResult().result()))))));
			}
		}
		return contents;
	}

	private static List<Map<String, Object>> toFunctionDeclarations(List<ToolSpec> tools) {
		List<Map<String, Object>> declarations = new ArrayList<>();
		for (ToolSpec tool : tools) {
			declarations.add(Map.of(
					"name", tool.name(),
					"description", tool.description(),
					"parameters", tool.parametersSchema()));
		}
		return declarations;
	}

	private LlmReply parseReply(String responseJson) {
		JsonNode root = objectMapper.readTree(responseJson);
		JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
		List<ToolCall> toolCalls = new ArrayList<>();
		StringBuilder text = new StringBuilder();
		for (JsonNode part : parts) {
			if (part.has("functionCall")) {
				JsonNode call = part.get("functionCall");
				String name = call.path("name").asString();
				Map<String, Object> args = call.has("args")
						? objectMapper.convertValue(call.get("args"), MAP_TYPE)
						: Map.of();
				String thoughtSignature = part.has("thoughtSignature")
						? part.get("thoughtSignature").asString()
						: null;
				log.warn(
						"Gemini function call: name={}, signaturePresent={}",
						name,
						thoughtSignature != null && !thoughtSignature.isBlank()
				);
				toolCalls.add(new ToolCall(name, args, thoughtSignature));
			} else if (part.has("text")) {
				text.append(part.get("text").asString());
			}
		}
		return new LlmReply(text.toString().trim(), List.copyOf(toolCalls));
	}
}
