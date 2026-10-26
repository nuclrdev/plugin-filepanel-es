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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.nuclr.plugin.core.panel.es.actions.EsActions;
import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionProfileStore;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;
import dev.nuclr.plugin.core.panel.es.support.FakeContext;
import dev.nuclr.plugin.core.panel.es.support.FakeTransport;
import dev.nuclr.plugin.core.panel.es.support.RecordingCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The actions over a canned cluster, run the way the commander runs them: on a plugin
 * instance that was only preinit-ed and init-ed, through {@code act} with no other
 * panel, no selection and no focused resource.
 */
class EsActionsTest {

	/** The schema keywords Commander accepts (its ActionSchema.KEYWORDS). */
	private static final Set<String> KEYWORDS = Set.of("type", "properties", "required", "enum", "items",
			"description", "default", "minimum", "maximum", "maxLength");

	private final ObjectMapper mapper = new ObjectMapper();
	private final List<String> secretsSeen = new ArrayList<>();
	private FakeTransport transport;
	private FakeContext context;
	private EsFilePanelPlugin plugin;
	private EsConnectionProfile profile;

	@BeforeEach
	void setUp() {
		transport = FakeTransport.sampleCluster();
		context = new FakeContext();
		plugin = new EsFilePanelPlugin((p, secret) -> {
			secretsSeen.add(secret);
			return transport;
		});
		plugin.preinit(context);
		plugin.init();
		profile = new ConnectionProfileStore(context.settings).add(EsConnectionProfile.builder()
				.name("Dev").url("http://localhost:9200").build());
	}

	@AfterEach
	void tearDown() {
		plugin.unload();
	}

	private RecordingCallback run(String id, Map<String, Object> args) {
		var callback = new RecordingCallback();
		plugin.act(null, id, List.of(), null, new HashMap<>(args), callback);
		return callback;
	}

	private Map<String, Object> ok(String id, Map<String, Object> args) {
		RecordingCallback callback = run(id, args);
		assertNull(callback.error, () -> id + " failed: " + callback.error);
		assertTrue(callback.completed, id + " should complete");
		assertNotNull(callback.result, id + " should report a result");
		return callback.result;
	}

	private String error(String id, Map<String, Object> args) {
		RecordingCallback callback = run(id, args);
		assertNotNull(callback.error, () -> id + " should fail, but returned " + callback.result);
		assertFalse(callback.completed);
		return callback.error;
	}

	@SuppressWarnings("unchecked")
	private static <T> T get(Map<String, Object> map, String key) {
		return (T) map.get(key);
	}

	private JsonNode lastBody() {
		return mapper.readTree(transport.bodies.get(transport.bodies.size() - 1));
	}

	// ------------------------------------------------------------------
	// actions.json
	// ------------------------------------------------------------------

	@Test
	void actionsJsonDeclaresExactlyTheHandledActionsAllReadOnly() {
		String json = plugin.getActionsJson();
		assertNotNull(json, "actions.json should be found next to the plugin class");
		JsonNode root = mapper.readTree(json);
		assertEquals(1, root.get("schemaVersion").asInt());

		var ids = new HashSet<String>();
		for (JsonNode action : root.get("actions")) {
			String id = action.get("id").asString();
			ids.add(id);
			assertTrue(id.matches("[a-z0-9._-]{1,48}") && id.contains("."), id);
			assertEquals("read", action.get("class").asString(), id);
			String doc = action.get("doc").asString();
			assertNotNull(EsFilePanelPlugin.class.getResource(doc), id + ": missing doc " + doc);
			checkSchema(action.get("input"), id + ".input");
			checkSchema(action.get("output"), id + ".output");
		}
		assertEquals(EsActions.IDS, ids);
	}

	private static void checkSchema(JsonNode schema, String where) {
		for (var entry : schema.properties()) {
			assertTrue(KEYWORDS.contains(entry.getKey()), where + ": '" + entry.getKey() + "' is not supported");
		}
		for (var property : schema.path("properties").properties()) {
			checkSchema(property.getValue(), where + "." + property.getKey());
		}
		for (JsonNode name : schema.path("required")) {
			assertTrue(schema.path("properties").has(name.asString()), where + ": required " + name);
		}
		if (schema.has("items")) {
			checkSchema(schema.get("items"), where + "[]");
		}
	}

	// ------------------------------------------------------------------
	// es.connections.list / es.indices.list
	// ------------------------------------------------------------------

	@Test
	void listsConnectionsWithoutSecrets() {
		context.credentials.secrets.put(profile.getId(), "s3cret");
		Map<String, Object> result = ok(EsActions.CONNECTIONS_LIST, Map.of());
		List<Map<String, Object>> connections = get(result, "connections");
		assertEquals(1, connections.size());
		assertEquals(profile.getId(), connections.get(0).get("id"));
		assertEquals("http://localhost:9200", connections.get(0).get("url"));
		assertEquals("none", connections.get(0).get("auth"));
		assertFalse(connections.toString().contains("s3cret"));
		assertTrue(transport.requests.isEmpty(), "listing connections must not connect");
	}

	@Test
	void unknownConnectionNamesTheSavedOnes() {
		String error = error(EsActions.INDICES_LIST, Map.of("connection", "nope"));
		assertTrue(error.contains("Dev"), error);
	}

	@Test
	void listsIndicesAndDataStreamsFilteredByWildcard() {
		Map<String, Object> all = ok(EsActions.INDICES_LIST, Map.of("connection", "dev"));
		List<Map<String, Object>> indices = get(all, "indices");
		assertEquals(List.of("archive", "logs", "metrics"), indices.stream().map(i -> i.get("name")).toList());
		assertEquals("data_stream", indices.get(2).get("type"));
		assertEquals(15L, indices.get(2).get("docs"));

		Map<String, Object> filtered = ok(EsActions.INDICES_LIST, Map.of("connection", "Dev", "nameLike", "LO*"));
		assertEquals(1, filtered.get("total"));
		List<Map<String, Object>> logs = get(filtered, "indices");
		assertEquals(List.of("current-logs"), logs.get(0).get("aliases"));

		Map<String, Object> limited = ok(EsActions.INDICES_LIST, Map.of("connection", "Dev", "limit", 1));
		assertEquals(true, limited.get("truncated"));
		assertEquals(3, limited.get("total"));
	}

	// ------------------------------------------------------------------
	// es.mapping
	// ------------------------------------------------------------------

	@Test
	void mappingIsAFlatFieldList() {
		Map<String, Object> result = ok(EsActions.MAPPING, Map.of("connection", "Dev", "index", "logs", "raw", true));
		List<Map<String, Object>> fields = get(result, "fields");
		var byName = new HashMap<Object, Map<String, Object>>();
		fields.forEach(f -> byName.put(f.get("field"), f));
		assertEquals("text", byName.get("message").get("type"));
		assertEquals("english", byName.get("message").get("analyzer"));
		assertEquals("keyword", byName.get("message.keyword").get("type"));
		assertEquals(false, byName.get("host.name").get("docValues"));
		assertFalse(byName.get("message").containsKey("docValues"));
		assertEquals("@timestamp", result.get("timeField"));
		assertEquals(List.of(), result.get("conflicts"));
		assertTrue(((Map<?, ?>) result.get("raw")).containsKey("properties"));
	}

	@Test
	void mappingOverSeveralIndicesShowsTypeConflicts() {
		transport.on("GET", "/metrics/_mapping", """
				{".ds-metrics-000001":{"mappings":{"properties":{"cpu":{"type":"long"}}}},
				 ".ds-metrics-000002":{"mappings":{"properties":{"cpu":{"type":"float"},"@timestamp":{"type":"date"}}}}}""");
		Map<String, Object> result = ok(EsActions.MAPPING, Map.of("connection", "Dev", "index", "metrics", "raw", true));
		assertEquals(2, result.get("indexCount"));
		assertEquals(List.of("cpu"), result.get("conflicts"));
		List<Map<String, Object>> fields = get(result, "fields");
		assertEquals("long | float", fields.get(0).get("type"));
		assertEquals(".ds-metrics-000002", result.get("rawFrom"));
	}

	@Test
	void mappingMergeIsConservativeAboutAnalyzersFlagsAndTheTimeField() {
		transport.on("GET", "/metrics/_mapping", """
				{".ds-metrics-000001":{"mappings":{"properties":{
				   "@timestamp":{"type":"keyword"},
				   "created":{"type":"date"},
				   "msg":{"type":"text","analyzer":"english"},
				   "host":{"type":"keyword","doc_values":false},
				   "tag":{"type":"keyword","index":false}}}},
				 ".ds-metrics-000002":{"mappings":{"properties":{
				   "@timestamp":{"type":"date"},
				   "created":{"type":"date_nanos"},
				   "msg":{"type":"text","analyzer":"standard"},
				   "host":{"type":"keyword"},
				   "tag":{"type":"keyword","index":false}}}}}""");
		Map<String, Object> result = ok(EsActions.MAPPING, Map.of("connection", "Dev", "index", "metrics"));
		var byName = new HashMap<Object, Map<String, Object>>();
		List<Map<String, Object>> fields = get(result, "fields");
		fields.forEach(f -> byName.put(f.get("field"), f));

		assertEquals("english | standard", byName.get("msg").get("analyzer"));
		assertEquals(false, byName.get("host").get("docValues"), "false as soon as one index says so");
		assertEquals(false, byName.get("tag").get("indexed"));
		// tag agrees everywhere, so it is not a conflict; the rest differ, created in its
		// date kind only.
		assertEquals(List.of("@timestamp", "created", "msg", "host"), result.get("conflicts"));
		// @timestamp is a keyword in one index; created is a date (of either kind) in both.
		assertEquals("created", result.get("timeField"));
	}

	@Test
	void mappingOfAMissingIndexReportsTheClusterError() {
		String error = error(EsActions.MAPPING, Map.of("connection", "Dev", "index", "nope"));
		assertTrue(error.startsWith("Dev: ") && error.contains("404"), error);
	}

	// ------------------------------------------------------------------
	// es.count / es.search
	// ------------------------------------------------------------------

	@Test
	void countSendsOnlyTheQuery() {
		transport.on("POST", "/logs/_count", "{\"count\":42}");
		Map<String, Object> result = ok(EsActions.COUNT,
				Map.of("connection", "Dev", "index", "logs", "query", Map.of("term", Map.of("level", "error"))));
		assertEquals(42L, result.get("count"));
		assertEquals("error", lastBody().path("query").path("term").path("level").asString());
	}

	@Test
	void searchBuildsTheBodyAndReturnsHits() {
		Map<String, Object> result = ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs",
				"query", Map.of("match", Map.of("message", "newest")),
				"sort", List.of(Map.of("@timestamp", "desc")),
				"fields", List.of("message"), "size", 2));
		JsonNode body = lastBody();
		assertEquals(2, body.path("size").asInt());
		assertEquals("newest", body.path("query").path("match").path("message").asString());
		assertEquals("desc", body.path("sort").get(0).path("@timestamp").asString());
		assertEquals("message", body.path("_source").get(0).asString());
		assertFalse(body.has("track_total_hits"));

		assertEquals(1234L, result.get("total"));
		assertEquals(false, result.get("totalIsLowerBound"));
		List<Map<String, Object>> hits = get(result, "hits");
		assertEquals("a1", hits.get(0).get("id"));
		assertEquals("newest", ((Map<?, ?>) hits.get(0).get("source")).get("message"));
		assertEquals(false, result.get("truncated"));
	}

	@Test
	void aHitTooLargeOnItsOwnComesBackWithoutItsSource() {
		String huge = "x".repeat(1_100_000);
		transport.on("POST", "/logs/_search", """
				{"hits":{"total":{"value":2},"hits":[
				  {"_index":"logs","_id":"big","_source":{"m":"%s"},"sort":[7]},
				  {"_index":"logs","_id":"small","_source":{"m":"ok"}}]}}""".formatted(huge));
		Map<String, Object> result = ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs"));
		List<Map<String, Object>> hits = get(result, "hits");
		assertEquals(1, hits.size());
		assertEquals("big", hits.get(0).get("id"));
		assertFalse(hits.get(0).containsKey("source"));
		assertEquals(List.of(7), hits.get(0).get("sort"));
		assertTrue(((String) hits.get(0).get("sourceLeftOut")).startsWith("11"), hits.get(0).toString());
		assertEquals(true, result.get("truncated"));
	}

	@Test
	void hitsStopAtTheFirstOneOverTheBudget() {
		String half = "x".repeat(600_000);
		transport.on("POST", "/logs/_search", """
				{"hits":{"total":{"value":3},"hits":[
				  {"_index":"logs","_id":"1","_source":{"m":"%s"}},
				  {"_index":"logs","_id":"2","_source":{"m":"%s"}},
				  {"_index":"logs","_id":"3","_source":{"m":"ok"}}]}}""".formatted(half, half));
		Map<String, Object> result = ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs"));
		List<Map<String, Object>> hits = get(result, "hits");
		assertEquals(List.of("1"), hits.stream().map(h -> h.get("id")).toList());
		assertTrue(hits.get(0).containsKey("source"));
		assertEquals(true, result.get("truncated"));
	}

	@Test
	void searchKeepsCommasBetweenTargetsButEncodesNames() {
		transport.on("POST", "/logs-*,a%2Fb/_search", "{\"hits\":{\"total\":{\"value\":0},\"hits\":[]}}");
		ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs-*, a/b"));
	}

	@Test
	void searchAfterNeedsASort() {
		String error = error(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs", "searchAfter", List.of(1)));
		assertTrue(error.contains("sort"), error);
	}

	@Test
	void everyRequestIsAReadAllowedByTheGuard() {
		transport.on("POST", "/logs/_count", "{\"count\":1}");
		ok(EsActions.INDICES_LIST, Map.of("connection", "Dev"));
		ok(EsActions.MAPPING, Map.of("connection", "Dev", "index", "logs"));
		ok(EsActions.COUNT, Map.of("connection", "Dev", "index", "logs"));
		ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs"));
		for (String request : transport.requests) {
			assertTrue(request.startsWith("GET ") || request.endsWith("/_search") || request.endsWith("/_count"),
					request);
		}
	}

	// ------------------------------------------------------------------
	// Connecting
	// ------------------------------------------------------------------

	@Test
	void missingSecretWithNoDisplayExplainsWhatTheUserMustDo() {
		var secured = new ConnectionProfileStore(context.settings).add(EsConnectionProfile.builder()
				.name("Secured").url("https://es:9200").authType(AuthType.API_KEY).build());
		String error = error(EsActions.SEARCH, Map.of("connection", secured.getId(), "index", "logs"));
		assertTrue(error.contains("Not connected to Secured"), error);
		assertTrue(secretsSeen.isEmpty());
	}

	@Test
	void rejectedCredentialsDropTheClientSoTheNextCallReconnects() {
		ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs"));
		transport.fail("POST", "/logs/_search", 401);
		assertTrue(error(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs")).contains("401"));
		assertEquals(1, secretsSeen.size());
		transport.errors.clear();
		ok(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs"));
		assertEquals(2, secretsSeen.size());
	}

	@Test
	void simultaneousFirstUseSharesOneClient() throws Exception {
		var opened = new java.util.concurrent.atomic.AtomicInteger();
		plugin.unload();
		plugin = new EsFilePanelPlugin((p, secret) -> {
			opened.incrementAndGet();
			try {
				Thread.sleep(200); // a slow first connect, so both callers arrive while it runs
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return transport;
		});
		plugin.preinit(context);
		plugin.init();

		var start = new java.util.concurrent.CountDownLatch(1);
		var results = new java.util.concurrent.ConcurrentLinkedQueue<RecordingCallback>();
		var threads = new ArrayList<Thread>();
		for (int i = 0; i < 4; i++) {
			threads.add(Thread.ofVirtual().start(() -> {
				try {
					start.await();
				} catch (InterruptedException e) {
					return;
				}
				results.add(run(EsActions.SEARCH, Map.of("connection", "Dev", "index", "logs")));
			}));
		}
		start.countDown();
		for (Thread thread : threads) {
			thread.join(10_000);
		}
		assertEquals(4, results.size());
		results.forEach(callback -> assertNull(callback.error, callback.error));
		assertEquals(1, opened.get(), "one connection for all four callers");
		assertFalse(transport.closed, "no caller's client was closed under it");
	}

	@Test
	void aCancelledCallSendsNothing() {
		ok(EsActions.INDICES_LIST, Map.of("connection", "Dev"));
		transport.requests.clear();
		var callback = new RecordingCallback();
		callback.cancelled.set(true);
		plugin.act(null, EsActions.SEARCH, List.of(), null, new HashMap<>(Map.of("connection", "Dev", "index", "logs")),
				callback);
		assertEquals("Cancelled.", callback.error);
		assertTrue(transport.requests.isEmpty(), transport.requests.toString());
	}
}
