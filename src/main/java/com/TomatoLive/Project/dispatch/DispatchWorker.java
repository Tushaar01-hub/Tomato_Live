package com.TomatoLive.Project.dispatch;

import com.TomatoLive.Project.rider.RiderLocationService;
import com.TomatoLive.Project.rider.RiderLocationService.NearbyRider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class DispatchWorker {

	private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
	private static final int MAX_JOBS_PER_TICK = 20;
	private static final int CANDIDATE_LIMIT = 20;

	private final JdbcClient jdbc;
	private final RiderLocationService locationService;
	private final TransactionTemplate transactionTemplate;
	private final double radiusKm;
	private final int offerTtlSeconds;

	public DispatchWorker(
			JdbcClient jdbc,
			RiderLocationService locationService,
			TransactionTemplate transactionTemplate,
			@Value("${app.dispatch-radius-km:10}") double radiusKm,
			@Value("${app.offer-ttl-seconds:30}") int offerTtlSeconds) {
		this.jdbc = jdbc;
		this.locationService = locationService;
		this.transactionTemplate = transactionTemplate;
		this.radiusKm = radiusKm;
		this.offerTtlSeconds = offerTtlSeconds;
	}

	@Scheduled(fixedDelay = 1000)
	public void processDueJobs() {
		for (int i = 0; i < MAX_JOBS_PER_TICK; i++) {
			try {
				Boolean claimed = transactionTemplate.execute(status -> processNextDueJob());
				if (!Boolean.TRUE.equals(claimed)) {
					break;
				}
			} catch (Exception ex) {
				log.error("Failed to process dispatch job", ex);
			}
		}
	}

	private boolean processNextDueJob() {
		List<JobRow> jobs = jdbc.sql("""
				SELECT id, order_id
				FROM dispatch_jobs
				WHERE status = 'PENDING' AND run_at <= now()
				ORDER BY run_at
				LIMIT 1
				FOR UPDATE SKIP LOCKED
				""")
				.query(JobRow.class)
				.list();

		if (jobs.isEmpty()) {
			return false;
		}
		processJob(jobs.getFirst());
		return true;
	}

	private void processJob(JobRow job) {
		OrderDispatchInfo order = jdbc.sql("""
				SELECT status, rider_id, pickup_lat, pickup_lng
				FROM orders
				WHERE id = :orderId
				""")
				.param("orderId", job.orderId())
				.query(OrderDispatchInfo.class)
				.single();

		if (!"READY".equals(order.status()) || order.riderId() != null) {
			jdbc.sql("UPDATE dispatch_jobs SET status = 'DONE' WHERE id = :id")
					.param("id", job.id())
					.update();
			expirePendingOfferAndRelease(job.orderId());
			return;
		}

		List<PendingOffer> pendingOffers = jdbc.sql("""
				SELECT id, rider_id, expires_at, (expires_at <= now()) AS expired
				FROM offers
				WHERE order_id = :orderId AND status = 'PENDING'
				""")
				.param("orderId", job.orderId())
				.query(PendingOffer.class)
				.list();

		if (!pendingOffers.isEmpty()) {
			PendingOffer pending = pendingOffers.getFirst();
			if (!pending.expired()) {
				jdbc.sql("UPDATE dispatch_jobs SET run_at = :runAt WHERE id = :id")
						.param("runAt", pending.expiresAt())
						.param("id", job.id())
						.update();
				return;
			}
			int expiredRows = jdbc.sql("""
					UPDATE offers
					SET status = 'EXPIRED'
					WHERE id = :offerId AND status = 'PENDING'
					""")
					.param("offerId", pending.id())
					.update();
			if (expiredRows == 1) {
				releaseRiderCapacity(pending.riderId());
			}
		}

		List<NearbyRider> candidates = selectCandidates(job.orderId(), order.pickupLat(), order.pickupLng());
		for (NearbyRider candidate : candidates) {
			int reserved = jdbc.sql("""
					UPDATE riders
					SET load = load + 1
					WHERE id = :id AND load < capacity
					""")
					.param("id", candidate.riderId())
					.update();

			if (reserved == 1) {
				OffsetDateTime expiresAt = jdbc.sql("""
						INSERT INTO offers (order_id, rider_id, status, expires_at)
						VALUES (:orderId, :riderId, 'PENDING', now() + make_interval(secs => :ttl))
						RETURNING expires_at
						""")
						.param("orderId", job.orderId())
						.param("riderId", candidate.riderId())
						.param("ttl", offerTtlSeconds)
						.query(OffsetDateTime.class)
						.single();

				jdbc.sql("""
						UPDATE dispatch_jobs
						SET run_at = :runAt, attempts = attempts + 1
						WHERE id = :id
						""")
						.param("runAt", expiresAt)
						.param("id", job.id())
						.update();
				return;
			}
		}

		jdbc.sql("""
				UPDATE dispatch_jobs
				SET run_at = now() + interval '3 seconds', attempts = attempts + 1
				WHERE id = :id
				""")
				.param("id", job.id())
				.update();
	}

	private List<NearbyRider> selectCandidates(long orderId, double pickupLat, double pickupLng) {
		List<NearbyRider> online = locationService.findNearestOnline(pickupLat, pickupLng, radiusKm, CANDIDATE_LIMIT);
		if (online.isEmpty()) {
			return List.of();
		}

		List<OfferHistory> history = jdbc.sql("""
				SELECT rider_id, status
				FROM offers
				WHERE order_id = :orderId
				""")
				.param("orderId", orderId)
				.query(OfferHistory.class)
				.list();

		Set<Long> anyOffer = new HashSet<>();
		Set<Long> liveOffer = new HashSet<>();
		Set<Long> expiredOffer = new HashSet<>();
		for (OfferHistory row : history) {
			anyOffer.add(row.riderId());
			if ("PENDING".equals(row.status()) || "ACCEPTED".equals(row.status())) {
				liveOffer.add(row.riderId());
			} else if ("EXPIRED".equals(row.status())) {
				expiredOffer.add(row.riderId());
			}
		}

		List<NearbyRider> neverOffered = online.stream()
				.filter(rider -> !anyOffer.contains(rider.riderId()))
				.toList();
		if (!neverOffered.isEmpty()) {
			return neverOffered;
		}

		return online.stream()
				.filter(rider -> !liveOffer.contains(rider.riderId()) && expiredOffer.contains(rider.riderId()))
				.toList();
	}

	private void expirePendingOfferAndRelease(long orderId) {
		List<Long> expiredRiderIds = jdbc.sql("""
				UPDATE offers
				SET status = 'EXPIRED'
				WHERE order_id = :orderId AND status = 'PENDING'
				RETURNING rider_id
				""")
				.param("orderId", orderId)
				.query(Long.class)
				.list();
		for (Long riderId : expiredRiderIds) {
			releaseRiderCapacity(riderId);
		}
	}

	private void releaseRiderCapacity(long riderId) {
		jdbc.sql("UPDATE riders SET load = GREATEST(0, load - 1) WHERE id = :id")
				.param("id", riderId)
				.update();
	}

	private record JobRow(long id, long orderId) {
	}

	private record OrderDispatchInfo(String status, Long riderId, double pickupLat, double pickupLng) {
	}

	private record PendingOffer(long id, long riderId, OffsetDateTime expiresAt, boolean expired) {
	}

	private record OfferHistory(long riderId, String status) {
	}
}
