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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.nuclr.plugin.core.panel.es.EsFilePanelPlugin;
import dev.nuclr.plugin.core.panel.es.PluginIds;
import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionProfileStore;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;
import dev.nuclr.plugin.core.panel.es.support.FakeContext;

class EsTransferTest {

	private final FakeContext context = new FakeContext();
	private final ConnectionProfileStore store = new ConnectionProfileStore(context.settings);
	private final EsFilePanelPlugin plugin = new EsFilePanelPlugin();

	EsTransferTest() {
		plugin.preinit(context);
	}

	/** One action through the plugin's act, as Commander sends it. */
	private Map<String, Object> act(String action, Map<String, Object> input) {
		var data = new HashMap<String, Object>(input);
		data.put("transfer.protocol", 1);
		if (!action.equals(EsTransfer.Describe)) {
			data.putIfAbsent("type", "connections");
		}
		plugin.act(null, action, List.of(), null, data, null);
		return data;
	}

	@Test
	void describeDeclaresTheConnectionsCategoryWithEveryFieldTagged() {
		var data = act(EsTransfer.Describe, Map.of());

		@SuppressWarnings("unchecked")
		var providers = (List<Map<String, Object>>) data.get("transfer.providers");
		assertEquals(1, providers.size());
		var provider = providers.getFirst();
		assertEquals("connections", provider.get("type"));
		assertEquals(1, provider.get("version"));
		assertEquals("Elasticsearch", provider.get("title"));
		var kinds = new HashMap<String, Object>();
		var suffixes = new HashMap<String, Object>();
		for (Object field : (List<?>) provider.get("fields")) {
			var map = (Map<?, ?>) field;
			String name = (String) map.get("name");
			assertTrue(name.matches("[A-Za-z][A-Za-z0-9_.-]{0,63}"), name);
			kinds.put(name, map.get("kind"));
			suffixes.put(name, map.get("credentialSuffix"));
		}
		assertEquals("PLAIN", kinds.get("name"));
		assertEquals("ROUTING", kinds.get("url"));
		assertEquals("PLAIN", kinds.get("authType"));
		assertEquals("PLAIN", kinds.get("username"));
		assertEquals("PATH", kinds.get("caCertPath"));
		assertEquals("ROUTING", kinds.get("trustAllCertificates"));
		assertEquals("SECRET", kinds.get("secret"));
		assertEquals("", suffixes.get("secret"), "the keychain key is the profile id itself");
		assertNull(suffixes.get("url"));
	}

	@Test
	void aSnapshotNeverCarriesASecretEvenOneLeftInTheUrl() {
		store.add(EsConnectionProfile.builder().id("a").name("logs").authType(AuthType.BASIC).username("elastic")
				.url("https://elastic:hunter2@es.internal:9200/?apiKey=abc&pretty=true").caCertPath("/certs/http_ca.crt")
				.trustAllCertificates(true).build());
		context.credentials.secrets.put("a", "keychain-password");

		@SuppressWarnings("unchecked")
		var row = ((List<Map<String, Object>>) act(EsTransfer.Snapshot, Map.of()).get("rows")).getFirst();

		assertEquals("a", row.get("rowId"));
		assertEquals("logs", row.get("label"));
		assertEquals(true, row.get("hasSecrets"));
		var fields = (Map<?, ?>) row.get("fields");
		assertEquals("https://es.internal:9200/?pretty=true", fields.get("url"));
		assertEquals("BASIC", fields.get("authType"));
		assertEquals("elastic", fields.get("username"));
		assertEquals("/certs/http_ca.crt", fields.get("caCertPath"));
		assertEquals("true", fields.get("trustAllCertificates"));
		assertFalse(fields.containsKey("secret"));
		assertFalse(fields.toString().contains("hunter2"));
		assertFalse(fields.toString().contains("abc"));
		assertFalse(fields.toString().contains("keychain-password"));
		fields.values().forEach(value -> assertTrue(value instanceof String));
	}

	@Test
	void readSecretsGivesTheKeychainSecretOrElseOneFromTheUrl() {
		store.add(EsConnectionProfile.builder().id("a").name("stored").authType(AuthType.API_KEY)
				.url("http://localhost:9200").build());
		store.add(EsConnectionProfile.builder().id("b").name("old url").authType(AuthType.BASIC)
				.url("http://elastic:from%40url@localhost:9200").build());
		store.add(EsConnectionProfile.builder().id("c").name("none").url("http://localhost:9200").build());
		context.credentials.secrets.put("a", "encoded-api-key");
		act(EsTransfer.Snapshot, Map.of());

		assertEquals(Map.of("secret", "encoded-api-key"),
				act(EsTransfer.ReadSecrets, Map.of("rowId", "a")).get("secrets"));
		assertEquals(Map.of("secret", "from@url"), act(EsTransfer.ReadSecrets, Map.of("rowId", "b")).get("secrets"));
		assertEquals(Map.of(), act(EsTransfer.ReadSecrets, Map.of("rowId", "c")).get("secrets"));
	}

	@Test
	void anEntryWithoutAnIdIsStillExportable() {
		context.settings.putRaw(PluginIds.PLUGIN_ID, "profiles.json", "[{\"name\":\"legacy\",\"url\":\"http://h:9200\"}]");

		@SuppressWarnings("unchecked")
		var row = ((List<Map<String, Object>>) act(EsTransfer.Snapshot, Map.of()).get("rows")).getFirst();

		assertEquals("#1", row.get("rowId"));
		assertEquals(false, row.get("hasSecrets"));
		assertEquals(Map.of(), act(EsTransfer.ReadSecrets, Map.of("rowId", "#1")).get("secrets"));
	}

	@Test
	void findEmbeddedSecretsNamesAUrlThatStillCarriesOne() {
		assertEquals(List.of("url"),
				act(EsTransfer.FindEmbeddedSecrets, Map.of("fields", Map.of("url", "https://u:p@h:9200"))).get("fieldNames"));
		assertEquals(List.of("url"),
				act(EsTransfer.FindEmbeddedSecrets, Map.of("fields", Map.of("url", "https://h:9200?ApiKey=x")))
						.get("fieldNames"));
		assertEquals(List.of(),
				act(EsTransfer.FindEmbeddedSecrets, Map.of("fields", Map.of("url", "https://h:9200/?pretty")))
						.get("fieldNames"));
		assertEquals(List.of(),
				act(EsTransfer.FindEmbeddedSecrets, Map.of("fields", Map.of("url", "my-deploy:ZXUtd2VzdC0xJGFiYyRkZWY=")))
						.get("fieldNames"), "a cloud id is not a secret");
	}

	@Test
	void applyAppendsUnderTheGivenIdsKeepsTheRestAndHandsBackWhatItStripped() {
		store.add(EsConnectionProfile.builder().id("existing").name("local").url("http://localhost:9200").build());

		var data = act(EsTransfer.Apply, Map.of("items", List.of(
				item("new-1", Map.of("name", "logs", "url", "https://elastic:crafted@es:9200?pretty=true",
						"authType", "BASIC", "caCertPath", "/certs/ca.crt", "trustAllCertificates", "true")),
				item("new-2", Map.of("url", "https://es:9200/?api_key=crafted-key", "authType", "API_KEY")),
				item("new-3", Map.of("url", "https://u:dropped@es:9200", "authType", "NONE")),
				item("new-4", Map.of("url", "http://h:9200", "authType", "NOT_A_TYPE")))));

		var all = store.loadAll();
		assertEquals(List.of("existing", "new-1", "new-2", "new-3", "new-4"),
				all.stream().map(EsConnectionProfile::getId).toList());
		var logs = store.findById("new-1");
		assertEquals("https://es:9200?pretty=true", logs.getUrl(), "a crafted file cannot put a password back");
		assertEquals(AuthType.BASIC, logs.getAuthType());
		assertEquals("elastic", logs.getUsername(), "the recovered password keeps its user");
		assertEquals("/certs/ca.crt", logs.getCaCertPath());
		assertTrue(logs.isTrustAllCertificates());
		assertEquals("https://es:9200/", store.findById("new-2").getUrl());
		assertEquals("Imported connection", store.findById("new-2").getName());
		assertEquals("https://es:9200", store.findById("new-3").getUrl());
		assertEquals(AuthType.NONE, store.findById("new-4").getAuthType());
		assertEquals(Map.of("new-1", Map.of("secret", "crafted"), "new-2", Map.of("secret", "crafted-key")),
				data.get("recoveredSecrets"));
		assertFalse(context.settings.get(PluginIds.PLUGIN_ID, "profiles.json").toString().contains("crafted"));
		assertFalse(context.settings.get(PluginIds.PLUGIN_ID, "profiles.json").toString().contains("dropped"));
		assertTrue(context.credentials.secrets.isEmpty(), "apply never writes the keychain");
	}

	@Test
	void applyWithNothingToRecoverPutsNoRecoveredSecrets() {
		var data = act(EsTransfer.Apply, Map.of("items", List.of(item("n", Map.of("url", "http://h:9200")))));

		assertFalse(data.containsKey("recoveredSecrets"));
		assertEquals("n", store.loadAll().getFirst().getId());
	}

	@Test
	void applyOverAnUnreadableStoreThrowsAndChangesNothing() {
		context.settings.putRaw(PluginIds.PLUGIN_ID, "profiles.json", "{not json");

		assertThrows(IllegalStateException.class,
				() -> act(EsTransfer.Apply, Map.of("items", List.of(item("n", Map.of("name", "x"))))));
		assertEquals("{not json", context.settings.get(PluginIds.PLUGIN_ID, "profiles.json"));
		assertThrows(IllegalStateException.class, () -> act(EsTransfer.Remove, Map.of("ids", List.of("n"))));
		assertEquals("{not json", context.settings.get(PluginIds.PLUGIN_ID, "profiles.json"));
	}

	@Test
	void aFailedWriteThrowsInsteadOfBeingSwallowed() {
		store.add(EsConnectionProfile.builder().id("existing").name("local").build());
		context.settings.failWrites = true;

		assertThrows(IllegalStateException.class,
				() -> act(EsTransfer.Apply, Map.of("items", List.of(item("n", Map.of("name", "x"))))));
		assertThrows(IllegalStateException.class, () -> act(EsTransfer.Remove, Map.of("ids", List.of("existing"))));
		context.settings.failWrites = false;
		assertEquals(List.of("existing"), store.loadAll().stream().map(EsConnectionProfile::getId).toList());
	}

	@Test
	void anItemWithoutAnIdIsRefusedAndNothingIsWritten() {
		store.add(EsConnectionProfile.builder().id("existing").name("local").build());

		assertThrows(IllegalArgumentException.class, () -> act(EsTransfer.Apply,
				Map.of("items", List.of(item("ok", Map.of("name", "x")), Map.of("fields", Map.of("name", "y"))))));
		assertEquals(List.of("existing"), store.loadAll().stream().map(EsConnectionProfile::getId).toList());
	}

	@Test
	void removeDeletesOnlyTheGivenIds() {
		store.add(EsConnectionProfile.builder().id("keep").name("a").build());
		store.add(EsConnectionProfile.builder().id("drop").name("b").build());
		context.credentials.secrets.put("drop", "s");

		act(EsTransfer.Remove, Map.of("ids", List.of("drop", "unknown")));

		assertEquals(List.of("keep"), store.loadAll().stream().map(EsConnectionProfile::getId).toList());
		assertEquals("s", context.credentials.secrets.get("drop"), "the keychain is Commander's to clean");
	}

	@Test
	void anotherProtocolVersionOrCategoryIsNotAnswered() {
		var data = new HashMap<String, Object>();
		data.put("transfer.protocol", 2);
		plugin.act(null, EsTransfer.Describe, List.of(), null, data, null);
		assertFalse(data.containsKey("transfer.providers"));

		var missing = new HashMap<String, Object>();
		plugin.act(null, EsTransfer.Describe, List.of(), null, missing, null);
		assertTrue(missing.isEmpty());

		var other = act(EsTransfer.Snapshot, Map.of("type", "profiles"));
		assertFalse(other.containsKey("rows"));

		store.add(EsConnectionProfile.builder().id("a").name("x").build());
		var apply = act(EsTransfer.Apply, Map.of("type", "profiles", "items", List.of(item("n", Map.of()))));
		assertFalse(apply.containsKey("recoveredSecrets"));
		assertEquals(List.of("a"), store.loadAll().stream().map(EsConnectionProfile::getId).toList());
	}

	@Test
	void everyProfileFieldIsDeclared() {
		var exported = new ArrayList<>(EsTransfer.fields(EsConnectionProfile.builder().id("i").name("n").url("u")
				.authType(AuthType.BEARER).username("us").caCertPath("c").trustAllCertificates(true).build()).keySet());
		assertTrue(EsTransfer.fieldNames().containsAll(exported), exported.toString());
		assertEquals(6, exported.size(), "every non-secret profile field is exported");
	}

	@Test
	void bearerTokensAreRecoveredFromATokenParameter() {
		var data = act(EsTransfer.Apply, Map.of("items", List.of(
				item("t", Map.of("url", "https://es:9200/?Access_Token=tok%2Fen#frag", "authType", "BEARER")))));

		assertEquals(Map.of("t", Map.of("secret", "tok/en")), data.get("recoveredSecrets"));
		assertEquals("https://es:9200/#frag", store.findById("t").getUrl());
	}

	private static Map<String, Object> item(String id, Map<String, String> fields) {
		return Map.of("newId", id, "fields", fields, "keyFiles", Map.of());
	}
}
