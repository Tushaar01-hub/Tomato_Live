package com.TomatoLive.Project.support;

import com.TomatoLive.Project.support.SupportService.SupportAskRequest;
import com.TomatoLive.Project.support.SupportService.SupportAskResponse;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
public class SupportController {

	private final SupportService supportService;

	public SupportController(SupportService supportService) {
		this.supportService = supportService;
	}

	@PostMapping("/ask")
	public SupportAskResponse ask(
			@Valid @RequestBody SupportAskRequest request,
			Authentication authentication) {
		return supportService.ask(request, authentication);
	}
}
