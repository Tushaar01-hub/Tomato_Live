package com.TomatoLive.Project.auth;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

final class JwtRolesConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

	@Override
	public Collection<GrantedAuthority> convert(Jwt jwt) {
		List<GrantedAuthority> authorities = new ArrayList<>();
		for (String role : roleNames(jwt.getClaim("roles"))) {
			String normalized = role.trim().toUpperCase(Locale.ROOT);
			if (normalized.isEmpty()) {
				continue;
			}
			if (!normalized.startsWith("ROLE_")) {
				normalized = "ROLE_" + normalized;
			}
			authorities.add(new SimpleGrantedAuthority(normalized));
		}
		return List.copyOf(authorities);
	}

	private static List<String> roleNames(Object claim) {
		if (claim instanceof Collection<?> values) {
			List<String> names = new ArrayList<>();
			for (Object value : values) {
				if (value != null) {
					names.add(value.toString());
				}
			}
			return names;
		}
		if (claim instanceof String value) {
			return List.of(value);
		}
		return List.of();
	}
}
