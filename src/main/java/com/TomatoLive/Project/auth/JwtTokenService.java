package com.TomatoLive.Project.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

@Service
public class JwtTokenService {

	private static final Duration TOKEN_TTL = Duration.ofHours(24);

	private final byte[] secretBytes;

	public JwtTokenService(@Value("${app.jwt-secret}") String secret) {
		byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
		if (bytes.length < 32) {
			throw new IllegalStateException("app.jwt-secret must be at least 32 bytes for HS256");
		}
		this.secretBytes = bytes;
	}

	public String createToken(long userId, String role) {
		Instant now = Instant.now();
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.subject(String.valueOf(userId))
				.claim("roles", List.of(role))
				.issueTime(Date.from(now))
				.expirationTime(Date.from(now.plus(TOKEN_TTL)))
				.build();
		try {
			SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
			jwt.sign(new MACSigner(secretBytes));
			return jwt.serialize();
		} catch (JOSEException ex) {
			throw new IllegalStateException("Failed to sign JWT", ex);
		}
	}
}
