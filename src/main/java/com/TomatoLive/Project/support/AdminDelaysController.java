package com.TomatoLive.Project.support;

import com.TomatoLive.Project.support.SupportTools.ActiveOrderDelay;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminDelaysController {

	private final SupportTools supportTools;

	public AdminDelaysController(SupportTools supportTools) {
		this.supportTools = supportTools;
	}

	@GetMapping("/delays")
	public DelaysSummaryResponse listDelays() {
		Map<DelayReason, List<Long>> grouped = new EnumMap<>(DelayReason.class);
		for (DelayReason reason : DelayReason.values()) {
			grouped.put(reason, new ArrayList<>());
		}
		for (ActiveOrderDelay item : supportTools.classifyAllNonFinalOrders()) {
			grouped.get(item.reason()).add(item.orderId());
		}

		Map<String, Integer> counts = new LinkedHashMap<>();
		Map<String, List<Long>> ordersByReason = new LinkedHashMap<>();
		for (DelayReason reason : DelayReason.values()) {
			List<Long> ids = List.copyOf(grouped.get(reason));
			counts.put(reason.name(), ids.size());
			ordersByReason.put(reason.name(), ids);
		}
		return new DelaysSummaryResponse(counts, ordersByReason);
	}

	public record DelaysSummaryResponse(
			Map<String, Integer> counts,
			@JsonProperty("orders_by_reason") Map<String, List<Long>> ordersByReason) {
	}
}
