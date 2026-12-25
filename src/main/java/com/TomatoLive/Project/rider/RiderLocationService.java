package com.TomatoLive.Project.rider;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
public class RiderLocationService {

	static final String GEO_KEY = "riders:geo";
	static final String LASTSEEN_KEY = "riders:lastseen";

	private final StringRedisTemplate redis;
	private final long offlineSeconds;

	public RiderLocationService(
			StringRedisTemplate redis,
			@Value("${app.rider-offline-seconds:60}") long offlineSeconds) {
		this.redis = redis;
		this.offlineSeconds = offlineSeconds;
	}

	public void recordLocation(long riderId, double lat, double lng) {
		long nowMillis = System.currentTimeMillis();
		String member = String.valueOf(riderId);
		redis.executePipelined(new SessionCallback<>() {
			@Override
			@SuppressWarnings("unchecked")
			public Object execute(RedisOperations operations) throws DataAccessException {
				operations.opsForGeo().add(GEO_KEY, new Point(lng, lat), member);
				operations.opsForZSet().add(LASTSEEN_KEY, member, nowMillis);
				return null;
			}
		});
	}

	public List<NearbyRider> findNearestOnline(double lat, double lng, double radiusKm, int limit) {
		if (limit <= 0 || radiusKm <= 0) {
			return List.of();
		}
		GeoResults<GeoLocation<String>> results = redis.opsForGeo().search(
				GEO_KEY,
				GeoReference.fromCoordinate(lng, lat),
				new Distance(radiusKm, Metrics.KILOMETERS),
				GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().sortAscending());
		if (results == null || results.getContent().isEmpty()) {
			return List.of();
		}

		List<GeoResult<GeoLocation<String>>> candidates = results.getContent();
		List<Object> lastSeenScores = redis.executePipelined(new SessionCallback<>() {
			@Override
			@SuppressWarnings("unchecked")
			public Object execute(RedisOperations operations) throws DataAccessException {
				for (GeoResult<GeoLocation<String>> candidate : candidates) {
					operations.opsForZSet().score(LASTSEEN_KEY, candidate.getContent().getName());
				}
				return null;
			}
		});

		long cutoffMillis = System.currentTimeMillis() - offlineMillis();
		List<NearbyRider> online = new ArrayList<>(Math.min(limit, candidates.size()));
		for (int i = 0; i < candidates.size() && online.size() < limit; i++) {
			Object scoreObj = lastSeenScores.get(i);
			if (!(scoreObj instanceof Double lastSeen) || lastSeen < cutoffMillis) {
				continue;
			}
			GeoResult<GeoLocation<String>> candidate = candidates.get(i);
			long riderId = Long.parseLong(candidate.getContent().getName());
			double distanceMetres = candidate.getDistance().getValue() * 1000.0;
			online.add(new NearbyRider(riderId, distanceMetres));
		}
		return List.copyOf(online);
	}

	public Optional<GeoPoint> getLocation(long riderId) {
		String member = String.valueOf(riderId);
		Double lastSeen = redis.opsForZSet().score(LASTSEEN_KEY, member);
		if (lastSeen == null || lastSeen < System.currentTimeMillis() - offlineMillis()) {
			return Optional.empty();
		}
		List<Point> positions = redis.opsForGeo().position(GEO_KEY, member);
		if (positions == null || positions.isEmpty() || positions.getFirst() == null) {
			return Optional.empty();
		}
		Point point = positions.getFirst();
		return Optional.of(new GeoPoint(point.getY(), point.getX()));
	}

	@Scheduled(fixedDelay = 10_000)
	public void sweepOfflineRiders() {
		double cutoff = System.currentTimeMillis() - offlineMillis();
		Set<String> stale = redis.opsForZSet().rangeByScore(LASTSEEN_KEY, Double.NEGATIVE_INFINITY, cutoff);
		if (stale == null || stale.isEmpty()) {
			return;
		}
		String[] members = stale.toArray(String[]::new);
		redis.opsForGeo().remove(GEO_KEY, members);
		redis.opsForZSet().remove(LASTSEEN_KEY, (Object[]) members);
	}

	private long offlineMillis() {
		return offlineSeconds * 1000L;
	}

	public record NearbyRider(long riderId, double distanceMetres) {
	}

	public record GeoPoint(double lat, double lng) {
	}
}
