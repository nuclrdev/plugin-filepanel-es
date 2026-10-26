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
package dev.nuclr.plugin.core.panel.es.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.nuclr.plugin.core.panel.es.client.EsClient;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexEntry;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexKind;
import dev.nuclr.plugin.core.panel.es.support.FakeTransport;
import tools.jackson.databind.ObjectMapper;

class IndexFilesTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static IndexEntry find(EsClient client, String name) throws Exception {
		return client.indices().stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
	}

	private static Map<String, String> byName(IndexFiles.Result result) {
		return result.files().stream()
				.collect(Collectors.toMap(IndexFiles.VirtualFile::name, IndexFiles.VirtualFile::content));
	}

	@Test
	void plainIndexGetsMappingFieldsSettingsDefaultsAndAliases() throws Exception {
		var client = new EsClient(FakeTransport.sampleCluster());
		var files = byName(IndexFiles.build(client, find(client, "logs"), new AtomicBoolean()));

		assertEquals(List.of(IndexFiles.MAPPING, IndexFiles.FIELDS, IndexFiles.SETTINGS, IndexFiles.SETTINGS_DEFAULTS,
				IndexFiles.ALIASES).stream().sorted().toList(), files.keySet().stream().sorted().toList());

		// The {"logs": {"mappings": ...}} wrapper is gone.
		assertTrue(MAPPER.readTree(files.get(IndexFiles.MAPPING)).has("properties"));

		var settings = MAPPER.readTree(files.get(IndexFiles.SETTINGS)).path("index");
		assertEquals("5s", settings.path("refresh_interval").asString());
		assertEquals("1", settings.path("number_of_shards").asString());
		for (String bookkeeping : List.of("uuid", "creation_date", "provided_name", "version")) {
			assertFalse(settings.has(bookkeeping), bookkeeping + " should be stripped");
		}

		assertEquals("1s", MAPPER.readTree(files.get(IndexFiles.SETTINGS_DEFAULTS)).path("index")
				.path("refresh_interval").asString());
		assertTrue(MAPPER.readTree(files.get(IndexFiles.ALIASES)).has("current-logs"));
	}

	@Test
	void dataStreamReadsItsWriteIndexAndAddsTheTemplate() throws Exception {
		var transport = FakeTransport.sampleCluster();
		var client = new EsClient(transport);
		IndexEntry metrics = find(client, "metrics");
		assertEquals(IndexKind.DATA_STREAM, metrics.kind());
		assertEquals(".ds-metrics-000002", metrics.concreteIndex());

		var files = byName(IndexFiles.build(client, metrics, new AtomicBoolean()));
		assertTrue(files.containsKey(IndexFiles.INDEX_TEMPLATE));
		assertTrue(files.get(IndexFiles.INDEX_TEMPLATE).contains("metrics-*"));
		// No defaults response is canned: a file the cluster cannot produce is left out.
		assertFalse(files.containsKey(IndexFiles.SETTINGS_DEFAULTS));
		assertTrue(transport.requests.contains("GET /.ds-metrics-000002/_mapping"));
	}

	@Test
	void cancellingStopsAfterTheMapping() throws Exception {
		var transport = FakeTransport.sampleCluster();
		var client = new EsClient(transport);
		IndexEntry logs = find(client, "logs");
		transport.requests.clear();

		var result = IndexFiles.build(client, logs, new AtomicBoolean(true));
		assertEquals(List.of("GET /logs/_mapping"), transport.requests);
		assertEquals(2, result.files().size());
	}

	@Test
	void fieldsCsvFlattensObjectsAndMultiFields() throws Exception {
		var mappings = MAPPER.readTree("""
				{"properties":{
				  "@timestamp":{"type":"date"},
				  "message":{"type":"text","analyzer":"english","fields":{"keyword":{"type":"keyword"}}},
				  "host":{"properties":{"name":{"type":"keyword","doc_values":false}}},
				  "tags":{"type":"nested","properties":{"k":{"type":"keyword","index":false}}}},
				 "runtime":{"day":{"type":"keyword"}}}""");
		Map<String, MappingFields.Field> fields = MappingFields.flatten(mappings).stream()
				.collect(Collectors.toMap(MappingFields.Field::path, Function.identity()));

		assertEquals("text", fields.get("message").type());
		assertEquals("english", fields.get("message").analyzer());
		assertEquals("keyword", fields.get("message.keyword").type());
		assertEquals("object", fields.get("host").type());
		assertEquals("false", fields.get("host.name").docValues());
		assertEquals("nested", fields.get("tags").type());
		assertEquals("false", fields.get("tags.k").index());
		assertEquals("keyword (runtime)", fields.get("day").type());

		String csv = MappingFields.toCsv(MappingFields.flatten(mappings));
		assertTrue(csv.startsWith("field,type,analyzer,index,doc_values\r\n"));
		assertTrue(csv.contains("message.keyword,keyword,,,\r\n"));
	}

	@Test
	void timeFieldPrefersAtTimestampThenAnyTopLevelDate() throws Exception {
		var both = MappingFields.flatten(MAPPER.readTree("""
				{"properties":{"created":{"type":"date"},"@timestamp":{"type":"date_nanos"}}}"""));
		assertEquals("@timestamp", MappingFields.timeField(both));

		var other = MappingFields.flatten(MAPPER.readTree("""
				{"properties":{"meta":{"properties":{"at":{"type":"date"}}},"created":{"type":"date"}}}"""));
		assertEquals("created", MappingFields.timeField(other));

		var none = MappingFields.flatten(MAPPER.readTree("""
				{"properties":{"@timestamp":{"type":"keyword"}}}"""));
		assertNull(MappingFields.timeField(none));
	}

	@Test
	void csvQuotesCellsThatNeedIt() {
		String csv = MappingFields.toCsv(List.of(new MappingFields.Field("a,b", "say \"hi\"", "", "", "")));
		assertTrue(csv.contains("\"a,b\",\"say \"\"hi\"\"\""));
	}
}
