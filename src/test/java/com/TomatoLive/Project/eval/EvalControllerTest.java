package com.TomatoLive.Project.eval;

import com.TomatoLive.Project.TestcontainersConfiguration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "app.eval-enabled=true")
class EvalControllerTest {

	private static final String VALID_BODY = """
			{
			  "riders": 2,
			  "restaurants": 1,
			  "customers": 3,
			  "near": {"lat": 12.9716, "lng": 77.5946},
			  "rider_capacity": 2
			}
			""";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private JwtDecoder jwtDecoder;

	@Test
	void worksWithoutAToken() throws Exception {
		MvcResult result = mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON)
						.content(VALID_BODY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.riders.length()").value(2))
				.andExpect(jsonPath("$.restaurants.length()").value(1))
				.andExpect(jsonPath("$.customers.length()").value(3))
				.andExpect(jsonPath("$.riders[0].capacity").value(2))
				.andReturn();

		JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
		long riderId = body.get("riders").get(0).get("id").asLong();
		String riderToken = body.get("riders").get(0).get("token").asString();

		Integer capacity = jdbc.sql("SELECT capacity FROM riders WHERE id = :id")
				.param("id", riderId)
				.query(Integer.class)
				.single();
		assertThat(capacity).isEqualTo(2);

		Jwt decoded = jwtDecoder.decode(riderToken);
		assertThat(decoded.getSubject()).isEqualTo(String.valueOf(riderId));
		assertThat(decoded.getClaimAsStringList("roles")).containsExactly("RIDER");
	}

	@Test
	void rejectsInvalidCountsWithValidationError() throws Exception {
		String badBody = """
				{
				  "riders": 501,
				  "restaurants": -1,
				  "customers": 1,
				  "near": {"lat": 12.9716, "lng": 77.5946},
				  "rider_capacity": 2
				}
				""";

		mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON)
						.content(badBody))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
				.andExpect(jsonPath("$.details.fields.riders").isArray())
				.andExpect(jsonPath("$.details.fields.restaurants").isArray());
	}

	@Nested
	@SpringBootTest
	@AutoConfigureMockMvc
	@Import(TestcontainersConfiguration.class)
	@TestPropertySource(properties = "app.eval-enabled=false")
	class WhenDisabled {

		@Autowired
		private MockMvc disabledMockMvc;

		@Test
		void returnsNotFound() throws Exception {
			disabledMockMvc.perform(post("/api/eval/actors")
							.contentType(MediaType.APPLICATION_JSON)
							.content(VALID_BODY))
					.andExpect(status().isNotFound())
					.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		}
	}
}
