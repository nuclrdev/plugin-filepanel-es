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

import java.io.IOException;

/**
 * The one way this plugin talks to a cluster: a request in, a JSON body out. Kept this
 * narrow so the whole plugin can be exercised against canned responses, and so
 * {@link ReadOnlyGuard} has a single place to stand.
 */
public interface EsTransport extends AutoCloseable {

	/**
	 * Send a request and return its body.
	 *
	 * @param method   {@code GET} or {@code POST}; anything else is refused
	 * @param path     path plus query string, starting with {@code /}
	 * @param jsonBody request body for a {@code POST}, or {@code null}
	 * @return the response body
	 * @throws EsHttpException when the cluster answers with an error status
	 * @throws IOException     when the request could not be made, or was refused as not read-only
	 */
	String send(String method, String path, String jsonBody) throws IOException;

	default String get(String path) throws IOException {
		return send("GET", path, null);
	}

	default String post(String path, String jsonBody) throws IOException {
		return send("POST", path, jsonBody);
	}

	@Override
	default void close() {
	}
}
