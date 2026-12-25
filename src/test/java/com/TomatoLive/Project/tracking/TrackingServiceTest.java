package com.TomatoLive.Project.tracking;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TrackingServiceTest {

	@Test
	void etaRoundsUpForKnownDistanceAndSpeed() {
		// 20 km/h = 5.5555... m/s
		TrackingService service = new TrackingService(20.0);

		// Same point -> 0 seconds
		assertThat(service.etaSeconds(12.9716, 77.5946, 12.9716, 77.5946)).isZero();

		// 1 degree latitude is ~111,195 m -> 0.01 degree is ~1,112 m (~201 seconds at 20 km/h)
		long eta = service.etaSeconds(12.9716, 77.5946, 12.9816, 77.5946);
		double distance = TrackingService.haversineMetres(12.9716, 77.5946, 12.9816, 77.5946);
		long expected = (long) Math.ceil(distance / (20_000.0 / 3600.0));
		assertThat(eta).isEqualTo(expected).isBetween(200L, 202L);
	}
}
