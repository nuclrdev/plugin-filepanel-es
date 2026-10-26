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
package dev.nuclr.plugin.core.panel.es;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.nuclr.platform.plugin.NuclrResource;
import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionProfileStore;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;
import dev.nuclr.plugin.core.panel.es.index.IndexFiles;
import dev.nuclr.plugin.core.panel.es.resource.EsResource;
import dev.nuclr.plugin.core.panel.es.resource.ResourceKind;
import dev.nuclr.plugin.core.panel.es.support.FakeContext;
import dev.nuclr.plugin.core.panel.es.support.FakeTransport;
import tools.jackson.databind.ObjectMapper;

class EsFilePanelPluginTest {

	private final List<String> secretsSeen = new ArrayList<>();
	private FakeTransport transport;
	private FakeContext context;
	private EsFilePanelPlugin plugin;

	@BeforeEach
	void setUp() {
		transport = FakeTransport.sampleCluster();
		context = new FakeContext();
		plugin = new EsFilePanelPlugin((profile, secret) -> {
			secretsSeen.add(secret);
			return transport;
		});
		plugin.preinit(context);
		plugin.init();
	}

	@AfterEach
	void tearDown() {
		plugin.unload();
	}

	private EsConnectionProfile saveProfile(AuthType auth) {
		return new ConnectionProfileStore(context.settings).add(EsConnectionProfile.builder()
				.name("Dev").url("http://localhost:9200").authType(auth).username("elastic").build());
	}

	private List<NuclrResource> open(NuclrResource resource) {
		return plugin.openResource(resource, new AtomicBoolean()).getEntries();
	}

	private static EsResource named(List<NuclrResource> entries, String name) {
		return (EsResource) entries.stream().filter(e -> e.getName().equals(name)).findFirst()
				.orElseThrow(() -> new AssertionError(name + " not in " + entries.stream().map(NuclrResource::getName).toList()));
	}

	private static String text(NuclrResource resource) throws Exception {
		try (var in = resource.openInputStream()) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	@Test
	void rootListsSavedConnections() {
		saveProfile(AuthType.NONE);
		var entries = open(EsResource.explorerRoot());
		assertEquals(List.of("Dev"), entries.stream().map(NuclrResource::getName).toList());
		assertEquals("http://localhost:9200", entries.get(0).getMetadata().get("URL"));
	}

	@Test
	void connectionListsIndicesAndDataStreamsButNotHiddenOrBackingIndices() {
		var profile = saveProfile(AuthType.NONE);
		var entries = open(EsResource.connection(profile));

		assertEquals(List.of("..", "archive", "logs", "metrics"), entries.stream().map(NuclrResource::getName).toList());
		var logs = named(entries, "logs");
		assertEquals("Index", logs.getMetadata().get("Type"));
		assertEquals("current-logs", logs.getMetadata().get("Aliases"));
		assertEquals(2048, logs.getLength());
		assertEquals("2.0 KB", logs.getMetadata().get("Size"));

		var metrics = named(entries, "metrics");
		assertEquals("Data stream", metrics.getMetadata().get("Type"));
		assertEquals("15", metrics.getMetadata().get("Docs"));
		assertEquals(150, metrics.getLength());

		assertEquals("closed", named(entries, "archive").getMetadata().get("Health"));
		assertEquals("Dev", plugin.getCurrentLocationDisplayText());
	}

	@Test
	void indexFolderHoldsDocsAndTheVirtualFiles() throws Exception {
		var profile = saveProfile(AuthType.NONE);
		var logs = named(open(EsResource.connection(profile)), "logs");
		var entries = open(logs);

		assertEquals(List.of("..", "docs", IndexFiles.MAPPING, IndexFiles.FIELDS, IndexFiles.SETTINGS,
				IndexFiles.SETTINGS_DEFAULTS, IndexFiles.ALIASES), entries.stream().map(NuclrResource::getName).toList());
		assertEquals(ResourceKind.CONNECTION, ((EsResource) entries.get(0)).getKind());

		var fields = named(entries, IndexFiles.FIELDS);
		assertFalse(fields.isFolder());
		assertNull(fields.getPath());
		assertTrue(text(fields).contains("message.keyword,keyword"));
		assertEquals(text(fields).getBytes(StandardCharsets.UTF_8).length, fields.getLength());
		assertEquals("Dev / logs", plugin.getCurrentLocationDisplayText());
	}

	@Test
	void docsFolderShowsTheNewestDocumentsSortedByTheTimeField() throws Exception {
		var profile = saveProfile(AuthType.NONE);
		var logs = named(open(EsResource.connection(profile)), "logs");
		var docs = named(open(logs), "docs");
		transport.bodies.clear();
		var entries = open(docs);

		assertEquals("..", entries.get(0).getName());
		var newest = named(entries, "a1.json");
		assertEquals("2026-10-26T10:00:00Z", newest.getMetadata().get("Timestamp"));
		assertEquals("newest", new ObjectMapper().readTree(text(newest)).path("message").asString());
		// An id with a slash still makes a file name, and keeps its own identity.
		var slashed = named(entries, EsResource.docFileName("a/2"));
		assertTrue(slashed.getName().startsWith("a_2~"), slashed.getName());
		assertNotEquals(newest.getUuid(), slashed.getUuid());

		String body = transport.bodies.get(transport.bodies.size() - 1);
		assertTrue(body.contains("\"@timestamp\""), body);
		assertTrue(body.contains("\"desc\""), body);
		assertTrue(body.contains("\"size\":" + EsFilePanelPlugin.DOC_CAP), body);

		var marker = (EsResource) entries.get(entries.size() - 1);
		assertEquals(ResourceKind.LIMIT_MARKER, marker.getKind());
		assertFalse(marker.isReadable());
		assertTrue(marker.getName().contains("1,234"), marker.getName());
	}

	@Test
	void docsFolderOpenedDirectlyLearnsTheTimeFieldFromTheMapping() {
		var profile = saveProfile(AuthType.NONE);
		open(EsResource.connection(profile));
		transport.bodies.clear();
		open(EsResource.docs(profile.getId(), "logs"));
		assertTrue(transport.bodies.get(transport.bodies.size() - 1).contains("@timestamp"));
	}

	@Test
	void storedSecretIsUsedWithoutPrompting() {
		var profile = saveProfile(AuthType.BASIC);
		context.credentials.secrets.put(profile.getId(), "s3cret");
		assertEquals(4, open(EsResource.connection(profile)).size());
		assertEquals(List.of("s3cret"), secretsSeen);
	}

	@Test
	void missingSecretWithNoDisplayToAskOnGivesAnEmptyListing() {
		var profile = saveProfile(AuthType.API_KEY);
		assertTrue(open(EsResource.connection(profile)).isEmpty());
		assertTrue(secretsSeen.isEmpty());
	}

	@Test
	void rejectedCredentialsDropTheClientSoTheNextOpenReconnects() {
		var profile = saveProfile(AuthType.NONE);
		open(EsResource.connection(profile));
		transport.fail("GET", "/_cat/indices?format=json&bytes=b&expand_wildcards=all&h=index,health,status,docs.count,store.size", 401);
		assertTrue(open(EsResource.connection(profile)).isEmpty());
		assertEquals(1, secretsSeen.size());
		open(EsResource.connection(profile));
		assertEquals(2, secretsSeen.size());
	}

	@Test
	void deletingAConnectionForgetsItsSecret() {
		var profile = saveProfile(AuthType.BASIC);
		context.credentials.secrets.put(profile.getId(), "s3cret");
		plugin.deleteConnections(List.of(profile.getId()));
		assertTrue(open(EsResource.explorerRoot()).isEmpty());
		assertTrue(context.credentials.secrets.isEmpty());
	}

	@Test
	void filesAndDocsOfferCopyAndNothingWrites() throws Exception {
		var profile = saveProfile(AuthType.NONE);
		var logs = named(open(EsResource.connection(profile)), "logs");
		var mapping = named(open(logs), IndexFiles.MAPPING);
		var keys = plugin.menuItems(mapping).stream().map(m -> m.getFunctionKey()).toList();
		assertTrue(keys.contains("F5"));
		assertFalse(keys.contains("F8"));
		assertFalse(transport.requests.stream().anyMatch(r -> r.startsWith("PUT") || r.startsWith("DELETE")));
	}

	@Test
	void documentsWhoseNamesWouldClashGetDistinctNames() {
		var profile = saveProfile(AuthType.NONE);
		open(EsResource.connection(profile));
		// The same id in two backing indices, and two ids differing only in case.
		transport.on("POST", "/metrics/_search", """
				{"hits":{"total":{"value":4},"hits":[
				  {"_index":".ds-metrics-000002","_id":"x","_source":{}},
				  {"_index":".ds-metrics-000001","_id":"x","_source":{}},
				  {"_index":".ds-metrics-000002","_id":"Ab","_source":{}},
				  {"_index":".ds-metrics-000002","_id":"aB","_source":{}}]}}""");
		var names = open(EsResource.docs(profile.getId(), "metrics")).stream().map(NuclrResource::getName)
				.filter(name -> !name.equals("..")).map(name -> name.toLowerCase(java.util.Locale.ROOT)).toList();
		assertEquals(4, names.size());
		assertEquals(4, new java.util.HashSet<>(names).size(), names.toString());
		assertTrue(names.contains("x.json") && names.contains("ab.json"), names.toString());
	}

	@Test
	void docFileNamesStaySafeAndDistinct() {
		assertEquals("plain-id_1.json", EsResource.docFileName("plain-id_1"));
		assertNotEquals(EsResource.docFileName("a/b"), EsResource.docFileName("a:b"));
		assertTrue(EsResource.docFileName("a/b").matches("a_b~[0-9a-f]{8}[.]json"), EsResource.docFileName("a/b"));
		assertTrue(EsResource.docFileName("CON").startsWith("CON~"));
		assertTrue(EsResource.docFileName("dot.").startsWith("dot.~"));
		assertTrue(EsResource.docFileName("").startsWith("~"));
		String longName = EsResource.docFileName("x".repeat(500));
		assertTrue(longName.length() < 140, longName);
		assertNotEquals(longName, EsResource.docFileName("x".repeat(501)));
		assertEquals(EsResource.docFileName("a/b"), EsResource.docFileName("a/b"), "stable across calls");
	}

	@Test
	void valueAtReadsNestedAndLiteralDottedKeys() throws Exception {
		var mapper = new ObjectMapper();
		assertEquals("x", EsFilePanelPlugin.valueAt(mapper.readTree("{\"a\":{\"b\":\"x\"}}"), "a.b"));
		assertEquals("y", EsFilePanelPlugin.valueAt(mapper.readTree("{\"a.b\":\"y\"}"), "a.b"));
		assertEquals("", EsFilePanelPlugin.valueAt(mapper.readTree("{}"), "a.b"));
	}
}
