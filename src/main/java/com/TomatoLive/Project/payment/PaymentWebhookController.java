package com.TomatoLive.Project.payment;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

	private final PaymentService paymentService;

	public PaymentWebhookController(PaymentService paymentService) {
		this.paymentService = paymentService;
	}

	@PostMapping("/webhook")
	public Map<String, String> handleWebhook(
			@RequestHeader(value = "X-Signature", required = false) String signature,
			@RequestBody String rawBody) {
		paymentService.handleWebhook(signature, rawBody);
		return Map.of("status", "ok");
	}
}
