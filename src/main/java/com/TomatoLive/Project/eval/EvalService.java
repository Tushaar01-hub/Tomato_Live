package com.TomatoLive.Project.eval;

import com.TomatoLive.Project.auth.JwtTokenService;
import com.TomatoLive.Project.eval.EvalActorsResponse.Actor;
import com.TomatoLive.Project.eval.EvalActorsResponse.RiderActor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
public class EvalService {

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

		List<Actor> restaurants = createSimpleActors(request.restaurants(), "RESTAURANT");
		List<Actor> customers = createSimpleActors(request.customers(), "CUSTOMER");
		return new EvalActorsResponse(List.copyOf(riders), restaurants, customers);
	}

	private List<Actor> createSimpleActors(int count, String role) {
		List<Actor> actors = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			long id = insertUser(role);
			actors.add(new Actor(id, tokenService.createToken(id, role)));
		}
		return List.copyOf(actors);
	}

	private long insertUser(String role) {
		return jdbc.sql("INSERT INTO users (role) VALUES (:role) RETURNING id")
				.param("role", role)
				.query(Long.class)
				.single();
	}
}
