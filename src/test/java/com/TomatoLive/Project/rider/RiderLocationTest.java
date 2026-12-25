package com.TomatoLive.Project.rider;

import com.TomatoLive.Project.TestcontainersConfiguration;
import com.TomatoLive.Project.auth.JwtTokenService;
import com.TomatoLive.Project.rider.RiderLocationService.NearbyRider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "app.rider-offline-seconds=1")
class RiderLocationTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private RiderLocationService locationService;

	@Autowired
	private JwtTokenService tokenService;

	@Autowired
	private StringRedisTemplate redis;

	@BeforeEach
	void clearRedis() {
		redis.delete(List.of(RiderLocationService.GEO_KEY, RiderLocationService.LASTSEEN_KEY));
	}

	@Test
	void pingStoresPositionAndOrdersNearestAndSweepsOffline() throws Exception {
		String rider1Token = tokenService.createToken(101L, "RIDER");
		String rider2Token = tokenService.createToken(102L, "RIDER");

		// Rider 101 cannot update rider 102's location
		mockMvc.perform(post("/api/riders/102/location")
						.header("Authorization", "Bearer " + rider1Token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"lat\":12.9716,\"lng\":77.5946}"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));

		// Rider 101 is closer (~110m), rider 102 is farther (~1.1km)
		mockMvc.perform(post("/api/riders/101/location")
						.header("Authorization", "Bearer " + rider1Token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"lat\":12.9726,\"lng\":77.5946}"))
				.andExpect(status().isNoContent());

		mockMvc.perform(post("/api/riders/102/location")
						.header("Authorization", "Bearer " + rider2Token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"lat\":12.9816,\"lng\":77.5946}"))
				.andExpect(status().isNoContent());

		assertThat(locationService.getLocation(101L)).isPresent();

		List<NearbyRider> nearest = locationService.findNearestOnline(12.9716, 77.5946, 5.0, 10);
		assertThat(nearest).extracting(NearbyRider::riderId).containsExactly(101L, 102L);
		assertThat(nearest.get(0).distanceMetres()).isLessThan(nearest.get(1).distanceMetres());

		// Wait past the 1-second offline timeout, then refresh only rider 102
		Thread.sleep(1500);
		mockMvc.perform(post("/api/riders/102/location")
						.header("Authorization", "Bearer " + rider2Token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"lat\":12.9816,\"lng\":77.5946}"))
				.andExpect(status().isNoContent());

		// Rider 101 is silent and excluded before sweep
		assertThat(locationService.getLocation(101L)).isEmpty();
		List<NearbyRider> afterTimeout = locationService.findNearestOnline(12.9716, 77.5946, 5.0, 10);
		assertThat(afterTimeout).extracting(NearbyRider::riderId).containsExactly(102L);

		// Sweeper removes silent rider 101 from both Redis sorted sets
		locationService.sweepOfflineRiders();
		assertThat(redis.opsForZSet().score(RiderLocationService.GEO_KEY, "101")).isNull();
		assertThat(redis.opsForZSet().score(RiderLocationService.LASTSEEN_KEY, "101")).isNull();
		assertThat(redis.opsForZSet().score(RiderLocationService.GEO_KEY, "102")).isNotNull();
	}
}
