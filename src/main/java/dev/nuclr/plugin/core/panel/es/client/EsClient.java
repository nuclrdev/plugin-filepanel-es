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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The cluster calls the panel needs, over an {@link EsTransport}. Every call is a read;
 * the transport's {@link ReadOnlyGuard} makes sure of it.
 */
public final class EsClient implements AutoCloseable {

	/** What {@code GET /} says about the cluster. */
	public record ClusterInfo(String clusterName, String version, String distribution) {

		/** "Elasticsearch 8.15.0" or "OpenSearch 2.17.1". */
		public String product() {
			String name = "opensearch".equalsIgnoreCase(distribution) ? "OpenSearch" : "Elasticsearch";
			return version == null || version.isBlank() ? name : name + " " + version;
		}
	}

	public enum IndexKind {
		INDEX, DATA_STREAM
	}

	/** One row of the connection listing: a plain index or a data stream. */
	public record IndexEntry(String name, IndexKind kind, String health, String status, long docsCount,
			long storeBytes, List<String> aliases, List<String> backingIndices, String template) {

		/** The index that answers for a data stream's mapping and settings: its newest (write) index. */
		public String concreteIndex() {
			return kind == IndexKind.DATA_STREAM && !backingIndices.isEmpty()
					? backingIndices.get(backingIndices.size() - 1)
					: name;
		}
	}

	/** A page of documents and how many matched in all. */
	public record SearchPage(List<Hit> hits, long total, boolean totalIsLowerBound) {
	}

	public record Hit(String index, String id, JsonNode source, JsonNode sortValues) {
	}

	private final EsTransport transport;
	private final ObjectMapper mapper = new ObjectMapper();

	public EsClient(EsTransport transport) {
		this.transport = transport;
	}

	public ObjectMapper mapper() {
		return mapper;
	}

	public ClusterInfo info() throws IOException {
		JsonNode root = json("/");
		JsonNode version = root.path("version");
		return new ClusterInfo(root.path("cluster_name").asString(""), version.path("number").asString(""),
				version.path("distribution").asString(""));
	}

	/** Raw JSON from a {@code GET}. */
	public JsonNode json(String path) throws IOException {
		return mapper.readTree(transport.get(path));
	}

	/** Raw JSON from a {@code POST}; the guard lets only the read endpoints through. */
	public JsonNode post(String path, JsonNode body) throws IOException {
		return mapper.readTree(transport.post(path, mapper.writeValueAsString(body)));
	}

	/** Raw JSON from a {@code GET}, or {@code null} when the cluster says 404 (or 400: not supported here). */
	public JsonNode jsonOrNull(String path) throws IOException {
		try {
			return json(path);
		} catch (EsHttpException e) {
			if (e.isNotFound() || e.status() == 400 || e.status() == 405) {
				return null;
			}
			throw e;
		}
	}

	/**
	 * Indices and data streams, without the hidden backing indices a data stream is made
	 * of: those are the stream's business, and listing them too doubles every entry.
	 */
	public List<IndexEntry> indices() throws IOException {
		Map<String, List<String>> aliasesByIndex = new HashMap<>();
		JsonNode aliases = jsonOrNull("/_cat/aliases?format=json&h=alias,index");
		if (aliases != null) {
			for (JsonNode row : aliases) {
				aliasesByIndex.computeIfAbsent(row.path("index").asString(""), k -> new ArrayList<>())
						.add(row.path("alias").asString(""));
			}
		}

		var result = new ArrayList<IndexEntry>();
		Set<String> backing = new HashSet<>();
		Map<String, long[]> statsByIndex = new HashMap<>();

		JsonNode cat = json("/_cat/indices?format=json&bytes=b&expand_wildcards=all"
				+ "&h=index,health,status,docs.count,store.size");
		for (JsonNode row : cat) {
			statsByIndex.put(row.path("index").asString(""),
					new long[] { asLong(row.path("docs.count")), asLong(row.path("store.size")) });
		}

		// Elasticsearch 7.9+ and OpenSearch; anything older answers 400/404 and simply has none.
		JsonNode streams = jsonOrNull("/_data_stream");
		if (streams != null) {
			for (JsonNode ds : streams.path("data_streams")) {
				var members = new ArrayList<String>();
				long docs = 0;
				long bytes = 0;
				for (JsonNode idx : ds.path("indices")) {
					String member = idx.path("index_name").asString("");
					members.add(member);
					backing.add(member);
					long[] stats = statsByIndex.get(member);
					if (stats != null) {
						docs += stats[0];
						bytes += stats[1];
					}
				}
				String name = ds.path("name").asString("");
				result.add(new IndexEntry(name, IndexKind.DATA_STREAM, ds.path("status").asString("").toLowerCase(Locale.ROOT),
						"open", docs, bytes, aliasesByIndex.getOrDefault(name, List.of()), List.copyOf(members),
						ds.path("template").asString(null)));
			}
		}

		for (JsonNode row : cat) {
			String name = row.path("index").asString("");
			// Hidden and system indices (.kibana, .security...) are noise in a browser; backing
			// indices are reached through their data stream.
			if (name.isEmpty() || name.startsWith(".") || backing.contains(name)) {
				continue;
			}
			long[] stats = statsByIndex.get(name);
			result.add(new IndexEntry(name, IndexKind.INDEX, row.path("health").asString(""),
					row.path("status").asString(""), stats[0], stats[1],
					aliasesByIndex.getOrDefault(name, List.of()), List.of(), null));
		}
		result.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
		return result;
	}

	/**
	 * The newest {@code size} documents, newest first when {@code timeField} names a date
	 * field, otherwise in whatever order the cluster returns them.
	 */
	public SearchPage latestDocuments(String indexOrStream, String timeField, int size) throws IOException {
		ObjectNode body = mapper.createObjectNode();
		body.put("size", size);
		body.put("track_total_hits", true);
		if (timeField != null) {
			ObjectNode sort = body.putArray("sort").addObject();
			sort.putObject(timeField).put("order", "desc").put("unmapped_type", "date");
		}
		JsonNode root = mapper.readTree(transport.post("/" + encode(indexOrStream) + "/_search", mapper.writeValueAsString(body)));
		JsonNode total = root.path("hits").path("total");
		long count = total.isNumber() ? total.asLong() : total.path("value").asLong(0);
		boolean lowerBound = "gte".equals(total.path("relation").asString(""));
		var hits = new ArrayList<Hit>();
		for (JsonNode hit : root.path("hits").path("hits")) {
			hits.add(new Hit(hit.path("_index").asString(""), hit.path("_id").asString(""), hit.path("_source"),
					hit.path("sort")));
		}
		return new SearchPage(hits, count, lowerBound);
	}

	/** An index or data-stream name made safe for a URL path segment. */
	public static String encode(String name) {
		return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
	}

	/**
	 * A target list such as {@code logs-*,orders} made safe for a URL path segment: each
	 * name encoded, the commas between them kept, so the cluster still sees several targets.
	 */
	public static String encodeTargets(String targets) {
		var parts = new ArrayList<String>();
		for (String part : targets.split(",")) {
			if (!part.isBlank()) {
				parts.add(encode(part.strip()));
			}
		}
		return String.join(",", parts);
	}

	private static long asLong(JsonNode node) {
		if (node.isNumber()) {
			return node.asLong();
		}
		try {
			return Long.parseLong(node.asString("0").trim());
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	@Override
	public void close() {
		transport.close();
	}
}
