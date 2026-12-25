package com.TomatoLive.Project.tracking;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
public class TrackingController {

	private final TrackingRegistry trackingRegistry;

	public TrackingController(TrackingRegistry trackingRegistry) {
		this.trackingRegistry = trackingRegistry;
	}

	@GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter track(@PathVariable long id, Authentication authentication) {
		return trackingRegistry.subscribe(id, authentication);
	}
}
