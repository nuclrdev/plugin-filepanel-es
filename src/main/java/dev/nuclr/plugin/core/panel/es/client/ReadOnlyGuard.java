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
package dev.nuclr.plugin.core.panel.es.client;

import java.util.Locale;
import java.util.Set;

/**
 * Decides whether a request is read-only, so that the plugin cannot change a cluster
 * whatever credentials it holds. Every request goes through {@link #check} before it
 * leaves the machine.
 *
 * <p>An allow-list, not a deny-list: {@code GET} is read-only by the REST API's own
 * convention, and {@code POST} is allowed only to the search endpoints, which take
 * their query as a body. Everything else ({@code PUT}, {@code DELETE},
 * {@code _update_by_query}, {@code _bulk}, {@code _close}...) is refused. A read-only
 * API key on the cluster side is still the recommended second lock.
 */
public final class ReadOnlyGuard {

	/** The last path segment a {@code POST} may end in. */
	private static final Set<String> POST_ENDPOINTS = Set.of("_search", "_count", "_field_caps", "_msearch");

	private ReadOnlyGuard() {
	}

	/** @return whether {@code method} on {@code path} cannot change the cluster */
	public static boolean allows(String method, String path) {
		if (method == null || path == null || !path.startsWith("/")) {
			return false;
		}
		String m = method.toUpperCase(Locale.ROOT);
		if (m.equals("GET") || m.equals("HEAD")) {
			return true;
		}
		if (!m.equals("POST")) {
			return false;
		}
		String bare = path;
		int query = bare.indexOf('?');
		if (query >= 0) {
			bare = bare.substring(0, query);
		}
		while (bare.endsWith("/") && bare.length() > 1) {
			bare = bare.substring(0, bare.length() - 1);
		}
		String last = bare.substring(bare.lastIndexOf('/') + 1);
		// _search/scroll would also be read-only, but nothing here needs it, so it stays out.
		return POST_ENDPOINTS.contains(last);
	}

	/** @throws ReadOnlyViolation when the request is not on the allow-list */
	public static void check(String method, String path) throws ReadOnlyViolation {
		if (!allows(method, path)) {
			throw new ReadOnlyViolation(method + " " + path);
		}
	}

	/** A request that could have changed the cluster, refused before it was sent. */
	public static final class ReadOnlyViolation extends java.io.IOException {

		private static final long serialVersionUID = 1L;

		ReadOnlyViolation(String request) {
			super("Refused, not a read-only request: " + request);
		}
	}
}
