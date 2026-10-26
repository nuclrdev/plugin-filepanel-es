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
package dev.nuclr.plugin.core.panel.es.support;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.nuclr.plugin.core.panel.es.client.EsHttpException;
import dev.nuclr.plugin.core.panel.es.client.EsTransport;
import dev.nuclr.plugin.core.panel.es.client.ReadOnlyGuard;

/**
 * Canned cluster: answers {@code "METHOD /path"} with a fixed body, 404 for anything
 * else, and records every request (and POST body) so tests can see what was asked. Runs
 * the real {@link ReadOnlyGuard} first, exactly as the HTTP transport does.
 */
public final class FakeTransport implements EsTransport {

	public final Map<String, String> responses = new HashMap<>();
	public final Map<String, Integer> errors = new HashMap<>();
	public final List<String> requests = new ArrayList<>();
	public final List<String> bodies = new ArrayList<>();
	public boolean closed;

	public FakeTransport on(String method, String path, String body) {
		responses.put(method + " " + path, body);
		return this;
	}

	public FakeTransport fail(String method, String path, int status) {
		errors.put(method + " " + path, status);
		return this;
	}

	@Override
	public String send(String method, String path, String jsonBody) throws IOException {
		ReadOnlyGuard.check(method, path);
		String key = method + " " + path;
		requests.add(key);
		bodies.add(jsonBody);
		Integer status = errors.get(key);
		if (status != null) {
			throw new EsHttpException(status, "HTTP " + status + " from " + path);
		}
		String body = responses.get(key);
		if (body == null) {
			throw new EsHttpException(404, "HTTP 404 from " + path);
		}
		return body;
	}

	@Override
	public void close() {
		closed = true;
	}

	/** A small cluster: index "logs" with @timestamp, data stream "metrics" over two backing indices. */
	public static FakeTransport sampleCluster() {
		return new FakeTransport()
				.on("GET", "/", """
						{"cluster_name":"dev","version":{"number":"8.15.0"}}""")
				.on("GET", "/_cat/aliases?format=json&h=alias,index", """
						[{"alias":"current-logs","index":"logs"}]""")
				.on("GET", "/_cat/indices?format=json&bytes=b&expand_wildcards=all&h=index,health,status,docs.count,store.size", """
						[{"index":"logs","health":"green","status":"open","docs.count":"3","store.size":"2048"},
						 {"index":".kibana_1","health":"green","status":"open","docs.count":"9","store.size":"10"},
						 {"index":".ds-metrics-000001","health":"yellow","status":"open","docs.count":"10","store.size":"100"},
						 {"index":".ds-metrics-000002","health":"yellow","status":"open","docs.count":"5","store.size":"50"},
						 {"index":"archive","health":"green","status":"close","docs.count":null,"store.size":null}]""")
				.on("GET", "/_data_stream", """
						{"data_streams":[{"name":"metrics","status":"YELLOW","template":"metrics-tpl",
						  "indices":[{"index_name":".ds-metrics-000001"},{"index_name":".ds-metrics-000002"}]}]}""")
				.on("GET", "/logs/_mapping", """
						{"logs":{"mappings":{"properties":{
						  "@timestamp":{"type":"date"},
						  "message":{"type":"text","analyzer":"english","fields":{"keyword":{"type":"keyword"}}},
						  "host":{"properties":{"name":{"type":"keyword","doc_values":false}}}}}}}""")
				.on("GET", "/logs/_settings", """
						{"logs":{"settings":{"index":{"number_of_shards":"1","uuid":"abc","creation_date":"1",
						  "provided_name":"logs","version":{"created":"8150099"},"refresh_interval":"5s"}}}}""")
				.on("GET", "/logs/_settings?include_defaults=true", """
						{"logs":{"settings":{},"defaults":{"index":{"refresh_interval":"1s"}}}}""")
				.on("GET", "/logs/_alias", """
						{"logs":{"aliases":{"current-logs":{}}}}""")
				.on("POST", "/logs/_search", """
						{"hits":{"total":{"value":1234,"relation":"eq"},"hits":[
						  {"_index":"logs","_id":"a1","_source":{"@timestamp":"2026-10-26T10:00:00Z","message":"newest"}},
						  {"_index":"logs","_id":"a/2","_source":{"@timestamp":"2026-10-26T09:00:00Z","message":"older"}}]}}""")
				.on("GET", "/.ds-metrics-000002/_mapping", """
						{".ds-metrics-000002":{"mappings":{"properties":{"@timestamp":{"type":"date"},"cpu":{"type":"float"}}}}}""")
				.on("GET", "/.ds-metrics-000002/_settings", """
						{".ds-metrics-000002":{"settings":{"index":{"hidden":"true"}}}}""")
				.on("GET", "/metrics/_alias", "{}")
				.on("GET", "/_index_template/metrics-tpl", """
						{"index_templates":[{"name":"metrics-tpl","index_template":{"index_patterns":["metrics-*"],"data_stream":{}}}]}""");
	}
}
