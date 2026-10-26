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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

class CloudIdTest {

	private static String cloudId(String decoded) {
		return "my-deployment:" + Base64.getEncoder().encodeToString(decoded.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void decodesHostAndEsUuid() {
		assertEquals("https://abc123.us-east-1.aws.found.io",
				CloudId.toUrl(cloudId("us-east-1.aws.found.io$abc123$kib456")));
	}

	@Test
	void keepsAnExplicitPort() {
		assertEquals("https://abc123.eu-west-1.aws.found.io:9243",
				CloudId.toUrl(cloudId("eu-west-1.aws.found.io:9243$abc123$kib456")));
	}

	@Test
	void plainUrlsAndJunkAreNotCloudIds() {
		assertNull(CloudId.toUrl("https://localhost:9200"));
		assertNull(CloudId.toUrl("localhost:9200"));
		assertNull(CloudId.toUrl(""));
		assertNull(CloudId.toUrl(null));
		assertNull(CloudId.toUrl(cloudId("only-a-host")));
	}

	@Test
	void profileUsesTheDecodedUrlWithoutATrailingSlash() {
		assertEquals("https://abc123.us-east-1.aws.found.io", EsConnectionProfile.builder()
				.url(cloudId("us-east-1.aws.found.io$abc123$kib456")).build().getEffectiveUrl());
		assertEquals("http://localhost:9200",
				EsConnectionProfile.builder().url(" http://localhost:9200/ ").build().getEffectiveUrl());
	}

	@Test
	void profileRoundTripsThroughTheStoreWithItsDefaults() {
		var store = new ConnectionProfileStore(new dev.nuclr.plugin.core.panel.es.support.FakeSettings());
		var saved = store.add(EsConnectionProfile.builder().name("Dev").url("http://localhost:9200").build());
		var loaded = store.findById(saved.getId());
		assertEquals("Dev", loaded.getName());
		assertEquals(AuthType.NONE, loaded.getAuthType());
	}
}
