/*

	Copyright 2026 Sergio, Nuclr (https://nuclr.dev)

	Licensed under the Apache License, Version 2.0 (the "License");
	you may not use this file except in compliance with the License.
	You may obtain a copy of the License at

	http://www.apache.org/licenses/LICENSE-2.0

	Unless required by applicable law or agreed to in writing, software
	distributed under the License is distributed on an "AS IS" BASIS,
	WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
	See the License for the specific language governing permissions and
	limitations under the License.

*/
package dev.nuclr.plugin.core.panel.es.transfer;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.nuclr.plugin.core.panel.es.connection.AuthType;

/**
 * Splits a connection URL into the URL without anything secret and the secret parts: the
 * user info ({@code //user:password@host}) and query parameters named like a credential
 * ({@code ?apiKey=...}, {@code ?password=...}, {@code ?token=...}).
 *
 * <p>The plugin never reads credentials from its URL (the HTTP client ignores user info,
 * and the secret goes in the Authorization header), so nothing is lost by stripping them;
 * the transfer only keeps one of them when it fits the connection's auth type and can
 * become its keychain secret (see {@link Split#secretFor}).
 */
final class EsUrlSecrets {

	/** Query parameter names (lower case) treated as secret. */
	private static final Set<String> SecretParameters = Set.of("password", "passwd", "pwd", "secret", "token",
			"accesstoken", "access_token", "apikey", "api_key", "api-key", "bearer", "bearer_token");

	private static final Set<String> PasswordParameters = Set.of("password", "passwd", "pwd");
	private static final Set<String> ApiKeyParameters = Set.of("apikey", "api_key", "api-key");
	private static final Set<String> TokenParameters = Set.of("token", "accesstoken", "access_token", "bearer",
			"bearer_token");

	private EsUrlSecrets() {
	}

	/** A URL taken apart: what may be saved and shown, and what was secret in it. */
	static final class Split {

		private final String url;
		private final String user;
		private final String password;
		private final Map<String, String> parameters;

		Split(String url, String user, String password, Map<String, String> parameters) {
			this.url = url;
			this.user = user;
			this.password = password;
			this.parameters = parameters;
		}

		/** The URL without user info or secret parameters ({@code null} stays {@code null}). */
		String url() {
			return url;
		}

		/** The user name from the user info, decoded, or {@code null}. */
		String user() {
			return user;
		}

		/** Whether anything was removed. */
		boolean hasSecrets() {
			return user != null || password != null || !parameters.isEmpty();
		}

		/**
		 * The removed secret that can stand in for the connection's own secret under
		 * {@code authType}: the user-info password for basic auth (or a {@code password}
		 * parameter), an {@code apiKey} parameter for an API key, a {@code token} parameter
		 * for a bearer token. {@code null} when none fits; the rest is simply dropped.
		 */
		String secretFor(AuthType authType) {
			if (authType == null) {
				return null;
			}
			return switch (authType) {
				case BASIC -> nonBlank(password) != null ? password : parameter(PasswordParameters);
				case API_KEY -> parameter(ApiKeyParameters);
				case BEARER -> parameter(TokenParameters);
				case NONE -> null;
			};
		}

		private String parameter(Set<String> names) {
			for (var entry : parameters.entrySet()) {
				if (names.contains(entry.getKey()) && nonBlank(entry.getValue()) != null) {
					return entry.getValue();
				}
			}
			return null;
		}
	}

	static Split split(String url) {
		if (url == null) {
			return new Split(null, null, null, Map.of());
		}
		int scheme = url.indexOf("://");
		if (scheme < 0) {
			// A cloud id (name:base64) or a bare host: no user info or query to strip.
			return new Split(url, null, null, Map.of());
		}
		int authorityStart = scheme + 3;
		int authorityEnd = url.length();
		for (int i = authorityStart; i < url.length(); i++) {
			char c = url.charAt(i);
			if (c == '/' || c == '?' || c == '#') {
				authorityEnd = i;
				break;
			}
		}
		String authority = url.substring(authorityStart, authorityEnd);
		String user = null;
		String password = null;
		int at = authority.lastIndexOf('@');
		if (at >= 0) {
			String info = authority.substring(0, at);
			int colon = info.indexOf(':');
			user = colon < 0 ? info : info.substring(0, colon);
			password = colon < 0 ? null : decode(info.substring(colon + 1));
			user = user.isEmpty() ? null : decode(user);
			if (user == null && password == null) {
				user = ""; // a bare "@" still counts as removed user info
			}
			authority = authority.substring(at + 1);
		}

		String rest = url.substring(authorityEnd);
		int fragmentAt = rest.indexOf('#');
		String fragment = fragmentAt < 0 ? "" : rest.substring(fragmentAt);
		String beforeFragment = fragmentAt < 0 ? rest : rest.substring(0, fragmentAt);
		int queryAt = beforeFragment.indexOf('?');
		String path = queryAt < 0 ? beforeFragment : beforeFragment.substring(0, queryAt);
		var removed = new LinkedHashMap<String, String>();
		var kept = new StringBuilder();
		if (queryAt >= 0) {
			for (String pair : beforeFragment.substring(queryAt + 1).split("&", -1)) {
				if (pair.isEmpty()) {
					continue;
				}
				int eq = pair.indexOf('=');
				String name = decode(eq < 0 ? pair : pair.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
				if (SecretParameters.contains(name)) {
					removed.putIfAbsent(name, eq < 0 ? "" : decode(pair.substring(eq + 1)));
					continue;
				}
				kept.append(kept.isEmpty() ? "?" : "&").append(pair);
			}
		}
		String stripped = url.substring(0, authorityStart) + authority + path + kept + fragment;
		return new Split(stripped, user, password, removed);
	}

	/** Percent-decoding only ({@code +} stays a plus, as in user info); malformed input is kept as is. */
	private static String decode(String text) {
		if (text.indexOf('%') < 0) {
			return text;
		}
		var bytes = new ByteArrayOutputStream();
		byte[] raw = text.getBytes(StandardCharsets.UTF_8);
		for (int i = 0; i < raw.length; i++) {
			if (raw[i] == '%' && i + 2 < raw.length) {
				int hi = Character.digit(raw[i + 1], 16);
				int lo = Character.digit(raw[i + 2], 16);
				if (hi < 0 || lo < 0) {
					return text;
				}
				bytes.write(hi * 16 + lo);
				i += 2;
			} else if (raw[i] == '%') {
				return text;
			} else {
				bytes.write(raw[i]);
			}
		}
		return bytes.toString(StandardCharsets.UTF_8);
	}

	private static String nonBlank(String value) {
		return value == null || value.isBlank() ? null : value;
	}
}
