package com.TomatoLive.Project.eval;

import java.util.List;

public record EvalActorsResponse(
		List<RiderActor> riders,
		List<Actor> restaurants,
		List<Actor> customers) {

	public record RiderActor(long id, String token, int capacity) {
	}

	public record Actor(long id, String token) {
	}
}
