package com.TomatoLive.Project.support;

import java.util.List;
import java.util.Map;

public interface LlmClient {

	boolean isAvailable();

	LlmReply chat(String systemPrompt, List<LlmTurn> conversation, List<ToolSpec> tools);

	record ToolSpec(String name, String description, Map<String, Object> parametersSchema) {
	}

	record ToolCall(
			String name,
			Map<String, Object> arguments,
			String thoughtSignature) {
	}

	record ToolResult(String name, Map<String, Object> result) {
	}

	record LlmTurn(String role, String text, List<ToolCall> toolCalls, ToolResult toolResult) {
		public static LlmTurn user(String text) {
			return new LlmTurn("user", text, List.of(), null);
		}

		public static LlmTurn assistantToolCalls(List<ToolCall> calls) {
			return new LlmTurn("model", null, calls, null);
		}

		public static LlmTurn toolResponse(String name, Map<String, Object> result) {
			return new LlmTurn("tool", null, List.of(), new ToolResult(name, result));
		}
	}

	record LlmReply(String text, List<ToolCall> toolCalls) {
		public boolean hasToolCalls() {
			return toolCalls != null && !toolCalls.isEmpty();
		}
	}
}
