package com.TomatoLive.Project.probe;

import com.TomatoLive.Project.common.error.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ValidationProbeController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class GlobalExceptionHandlerTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	void missingHeaderUsesTheCommonErrorShape() throws Exception {
		mockMvc.perform(post("/api/probe")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"total\":10}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("BAD_REQUEST"))
				.andExpect(jsonPath("$.message").value("Required header 'Idempotency-Key' is missing"))
				.andExpect(jsonPath("$.details.header").value("Idempotency-Key"));
	}

	@Test
	void invalidBodyListsFieldErrors() throws Exception {
		mockMvc.perform(post("/api/probe")
						.header("Idempotency-Key", "key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"total\":0}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.message").value("Invalid request"))
				.andExpect(jsonPath("$.details.fields.total[0]").exists());
	}

	@Test
	void malformedJsonDoesNotEchoTheParserDetail() throws Exception {
		mockMvc.perform(post("/api/probe")
						.header("Idempotency-Key", "key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("BAD_REQUEST"))
				.andExpect(jsonPath("$.message").value("Request body could not be read"))
				.andExpect(jsonPath("$.details").isMap());
	}

	@Test
	void pathValidationUsesTheSameShape() throws Exception {
		mockMvc.perform(get("/api/probe/0"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.details.fields.id[0]").exists());
	}

	@Test
	void applicationErrorKeepsItsCode() throws Exception {
		mockMvc.perform(get("/api/probe/boom"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("CONFLICT"))
				.andExpect(jsonPath("$.message").value("Already processed"))
				.andExpect(jsonPath("$.details").isMap());
	}

	@Test
	void unexpectedErrorHidesTheExceptionText() throws Exception {
		mockMvc.perform(get("/api/probe/crash"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
				.andExpect(jsonPath("$.message").value("Something went wrong"))
				.andExpect(jsonPath("$.details").isMap());
	}

	@Test
	void validRequestIsNotRewritten() throws Exception {
		mockMvc.perform(post("/api/probe")
						.header("Idempotency-Key", "key-1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"total\":10}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.ok").value(true));
	}
}
