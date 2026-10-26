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
package dev.nuclr.plugin.core.panel.es.connection;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Decodes an Elastic Cloud id. The id is {@code deployment-name:base64}, and the base64
 * part decodes to {@code host$es-uuid$kibana-uuid}, where the host may carry a port
 * ({@code host:9243}). The cluster then answers at {@code https://es-uuid.host[:port]}.
 */
public final class CloudId {

	private CloudId() {
	}

	/**
	 * @return the https URL the cloud id points at, or {@code null} when {@code text} is
	 *         not a cloud id (a plain URL, blank, or malformed)
	 */
	public static String toUrl(String text) {
		if (text == null || text.isBlank() || text.contains("://")) {
			return null;
		}
		int colon = text.indexOf(':');
		if (colon < 0 || colon == text.length() - 1) {
			return null;
		}
		String decoded;
		try {
			decoded = new String(Base64.getDecoder().decode(text.substring(colon + 1).trim()), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return null;
		}
		String[] parts = decoded.split("\\$");
		if (parts.length < 2 || parts[0].isBlank() || parts[1].isBlank()) {
			return null;
		}
		String host = parts[0];
		String port = "";
		int portAt = host.lastIndexOf(':');
		if (portAt > 0) {
			port = host.substring(portAt);
			host = host.substring(0, portAt);
		}
		return "https://" + parts[1] + "." + host + port;
	}
}
