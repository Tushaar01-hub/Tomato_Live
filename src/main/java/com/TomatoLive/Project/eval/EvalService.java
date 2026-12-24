package com.TomatoLive.Project.eval;

import com.TomatoLive.Project.auth.JwtTokenService;
import com.TomatoLive.Project.eval.EvalActorsRequest.Near;
import com.TomatoLive.Project.eval.EvalActorsResponse.Actor;
import com.TomatoLive.Project.eval.EvalActorsResponse.RiderActor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class EvalService {

	private static final double SCATTER_DEGREES = 0.009;

	private final JdbcClient jdbc;
	private final JwtTokenService tokenService;

	public EvalService(JdbcClient jdbc, JwtTokenService tokenService) {
		this.jdbc = jdbc;
		this.tokenService = tokenService;
	}

	@Transactional
	public EvalActorsResponse createActors(EvalActorsRequest request) {
		List<RiderActor> riders = new ArrayList<>(request.riders());
		for (int i = 0; i < request.riders(); i++) {
			long id = insertUser("RIDER");
			jdbc.sql("INSERT INTO riders (id, capacity) VALUES (:id, :capacity)")
					.param("id", id)
					.param("capacity", request.riderCapacity())
					.update();
			riders.add(new RiderActor(id, tokenService.createToken(id, "RIDER"), request.riderCapacity()));
		}

		List<Actor> restaurants = createRestaurants(request.restaurants(), request.near());
		List<Actor> customers = createCustomers(request.customers());
		return new EvalActorsResponse(List.copyOf(riders), restaurants, customers);
	}

	private List<Actor> createRestaurants(int count, Near near) {
		List<Actor> actors = new ArrayList<>(count);
		ThreadLocalRandom random = ThreadLocalRandom.current();
		for (int i = 0; i < count; i++) {
			double lat = clamp(near.lat() + random.nextDouble(-SCATTER_DEGREES, SCATTER_DEGREES), -90.0, 90.0);
			double lng = clamp(near.lng() + random.nextDouble(-SCATTER_DEGREES, SCATTER_DEGREES), -180.0, 180.0);
			long id = jdbc.sql("INSERT INTO users (role, lat, lng) VALUES ('RESTAURANT', :lat, :lng) RETURNING id")
					.param("lat", lat)
					.param("lng", lng)
					.query(Long.class)
					.single();
			actors.add(new Actor(id, tokenService.createToken(id, "RESTAURANT")));
		}
		return List.copyOf(actors);
	}

	private List<Actor> createCustomers(int count) {
		List<Actor> actors = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			long id = insertUser("CUSTOMER");
			actors.add(new Actor(id, tokenService.createToken(id, "CUSTOMER")));
		}
		return List.copyOf(actors);
	}

	private long insertUser(String role) {
		return jdbc.sql("INSERT INTO users (role) VALUES (:role) RETURNING id")
				.param("role", role)
				.query(Long.class)
				.single();
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}
}
