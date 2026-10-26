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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Pulls the human-readable reason out of an error body, which may or may not be JSON. */
final class ErrorText {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final int MAX = 300;

	private ErrorText() {
	}

	static String reason(String body) {
		if (body == null || body.isBlank()) {
			return "(no details)";
		}
		try {
			JsonNode root = MAPPER.readTree(body);
			JsonNode error = root.path("error");
			if (error.isString()) {
				return clip(error.asString());
			}
			String type = error.path("type").asString("");
			String reason = error.path("reason").asString("");
			if (!reason.isBlank()) {
				return clip(type.isBlank() ? reason : type + ": " + reason);
			}
		} catch (Exception notJson) {
			// fall through to the raw text
		}
		return clip(body.strip());
	}

	private static String clip(String text) {
		return text.length() <= MAX ? text : text.substring(0, MAX) + "...";
	}
}
