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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;

class ReadOnlyGuardTest {

	@Test
	void getAndHeadAreAlwaysAllowed() {
		assertTrue(ReadOnlyGuard.allows("GET", "/"));
		assertTrue(ReadOnlyGuard.allows("get", "/logs/_mapping"));
		assertTrue(ReadOnlyGuard.allows("HEAD", "/logs"));
	}

	@Test
	void postIsAllowedOnlyToSearchEndpoints() {
		assertTrue(ReadOnlyGuard.allows("POST", "/logs/_search"));
		assertTrue(ReadOnlyGuard.allows("POST", "/logs/_search?typed_keys=true"));
		assertTrue(ReadOnlyGuard.allows("POST", "/logs/_count/"));
		assertTrue(ReadOnlyGuard.allows("POST", "/_field_caps"));

		assertFalse(ReadOnlyGuard.allows("POST", "/logs/_doc"));
		assertFalse(ReadOnlyGuard.allows("POST", "/logs/_update_by_query"));
		assertFalse(ReadOnlyGuard.allows("POST", "/logs/_delete_by_query?q=/_search"));
		assertFalse(ReadOnlyGuard.allows("POST", "/_bulk"));
		assertFalse(ReadOnlyGuard.allows("POST", "/logs/_close"));
		assertFalse(ReadOnlyGuard.allows("POST", "/logs/_search/template"));
	}

	@Test
	void everyOtherMethodIsRefused() {
		assertFalse(ReadOnlyGuard.allows("PUT", "/logs"));
		assertFalse(ReadOnlyGuard.allows("DELETE", "/logs"));
		assertFalse(ReadOnlyGuard.allows("PATCH", "/logs/_search"));
		assertFalse(ReadOnlyGuard.allows(null, "/"));
		assertFalse(ReadOnlyGuard.allows("GET", "logs"));
	}

	@Test
	void theHttpTransportRefusesBeforeTouchingTheNetwork() throws Exception {
		var profile = EsConnectionProfile.builder().url("http://127.0.0.1:1").build();
		try (var transport = new HttpEsTransport(profile, null)) {
			assertThrows(ReadOnlyGuard.ReadOnlyViolation.class, () -> transport.send("DELETE", "/logs", null));
			assertThrows(ReadOnlyGuard.ReadOnlyViolation.class, () -> transport.send("POST", "/_bulk", "{}"));
		}
	}

	@Test
	void authorizationHeaders() {
		assertEquals(null, HttpEsTransport.authorizationHeader(AuthType.NONE, "u", "p"));
		assertEquals(null, HttpEsTransport.authorizationHeader(AuthType.BASIC, "u", null));
		assertEquals("Basic dTpw", HttpEsTransport.authorizationHeader(AuthType.BASIC, "u", "p"));
		assertEquals("ApiKey aWQ6a2V5", HttpEsTransport.authorizationHeader(AuthType.API_KEY, null, "id:key"));
		assertEquals("ApiKey aWQ6a2V5", HttpEsTransport.authorizationHeader(AuthType.API_KEY, null, " aWQ6a2V5 "));
		assertEquals("Bearer tok", HttpEsTransport.authorizationHeader(AuthType.BEARER, null, "tok"));
	}

	@Test
	void errorReasonComesOutOfTheJsonBody() {
		assertEquals("index_not_found_exception: no such index [x]", ErrorText.reason("""
				{"error":{"type":"index_not_found_exception","reason":"no such index [x]"},"status":404}"""));
		assertEquals("Unauthorized", ErrorText.reason("Unauthorized"));
		assertEquals("(no details)", ErrorText.reason(""));
	}
}
