package com.TomatoLive.Project.tracking;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class TrackingService {

	private static final double EARTH_RADIUS_METRES = 6_371_000.0;

	private final double speedMetresPerSecond;

	public TrackingService(@Value("${app.rider-speed-kmh:20}") double riderSpeedKmh) {
		if (riderSpeedKmh <= 0) {
			throw new IllegalArgumentException("app.rider-speed-kmh must be positive");
		}
		this.speedMetresPerSecond = riderSpeedKmh * 1000.0 / 3600.0;
	}

	public long etaSeconds(double fromLat, double fromLng, double toLat, double toLng) {
		double distanceMetres = haversineMetres(fromLat, fromLng, toLat, toLng);
		if (distanceMetres <= 0) {
			return 0L;
		}
		return (long) Math.ceil(distanceMetres / speedMetresPerSecond);
	}

	public Long etaForOrder(
			String status,
			double riderLat,
			double riderLng,
			double pickupLat,
			double pickupLng,
			double dropoffLat,
			double dropoffLng) {
		if ("DELIVERED".equals(status) || "CANCELLED".equals(status)) {
			return null;
		}
		if ("PICKED_UP".equals(status)) {
			return etaSeconds(riderLat, riderLng, dropoffLat, dropoffLng);
		}
		return etaSeconds(riderLat, riderLng, pickupLat, pickupLng);
	}

	public static double haversineMetres(double lat1, double lng1, double lat2, double lng2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLng = Math.toRadians(lng2 - lng1);
		double rLat1 = Math.toRadians(lat1);
		double rLat2 = Math.toRadians(lat2);
		double sinLat = Math.sin(dLat / 2.0);
		double sinLng = Math.sin(dLng / 2.0);
		double a = sinLat * sinLat + Math.cos(rLat1) * Math.cos(rLat2) * sinLng * sinLng;
		double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
		return EARTH_RADIUS_METRES * c;
	}
}
