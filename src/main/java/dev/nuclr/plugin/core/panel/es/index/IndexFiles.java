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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.nuclr.plugin.core.panel.es.client.EsClient;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexEntry;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the virtual files shown inside an index or data-stream folder:
 *
 * <pre>
 * _mapping.json           the mapping, without the {"index": {"mappings": ...}} wrapper
 * _fields.csv             one row per field: path, type, analyzer, index, doc_values
 * _settings.json          settings, minus the read-only bookkeeping (uuid, creation date...)
 * _settings_defaults.json every default the index runs with, from include_defaults=true
 * _aliases.json           aliases pointing at it
 * _index_template.json    data streams only: the template that really controls the mapping
 * </pre>
 *
 * Content is fetched when the folder is opened, so each file has a true size and opens
 * instantly. A file the cluster cannot produce (a 404, or an endpoint this version
 * lacks) is left out rather than failing the folder.
 */
public final class IndexFiles {

	public static final String MAPPING = "_mapping.json";
	public static final String FIELDS = "_fields.csv";
	public static final String SETTINGS = "_settings.json";
	public static final String SETTINGS_DEFAULTS = "_settings_defaults.json";
	public static final String ALIASES = "_aliases.json";
	public static final String INDEX_TEMPLATE = "_index_template.json";

	/**
	 * Settings the cluster maintains itself. They differ between any two indices, so they
	 * only get in the way when comparing settings or copying them into a template.
	 */
	static final Set<String> BOOKKEEPING = Set.of("uuid", "creation_date", "version", "provided_name", "history_uuid",
			"resize", "routing_partition_size_original");

	/** One built file. */
	public record VirtualFile(String name, String content) {
	}

	/** Everything learned while building the files, reused by the docs listing. */
	public record Result(List<VirtualFile> files, List<MappingFields.Field> fields) {
	}

	private IndexFiles() {
	}

	public static Result build(EsClient client, IndexEntry entry, AtomicBoolean cancelled) throws IOException {
		var files = new ArrayList<VirtualFile>();
		String concrete = EsClient.encode(entry.concreteIndex());
		List<MappingFields.Field> fields = List.of();

		JsonNode mappingResponse = client.jsonOrNull("/" + concrete + "/_mapping");
		if (mappingResponse != null) {
			JsonNode mappings = unwrap(mappingResponse).path("mappings");
			files.add(new VirtualFile(MAPPING, pretty(client, mappings)));
			fields = MappingFields.flatten(mappings);
			files.add(new VirtualFile(FIELDS, MappingFields.toCsv(fields)));
		}
		if (isCancelled(cancelled)) {
			return new Result(files, fields);
		}

		JsonNode settingsResponse = client.jsonOrNull("/" + concrete + "/_settings");
		if (settingsResponse != null) {
			JsonNode settings = unwrap(settingsResponse).path("settings").deepCopy();
			if (settings.path("index") instanceof ObjectNode index) {
				BOOKKEEPING.forEach(index::remove);
			}
			files.add(new VirtualFile(SETTINGS, pretty(client, settings)));
		}
		if (isCancelled(cancelled)) {
			return new Result(files, fields);
		}

		JsonNode defaultsResponse = client.jsonOrNull("/" + concrete + "/_settings?include_defaults=true");
		if (defaultsResponse != null) {
			files.add(new VirtualFile(SETTINGS_DEFAULTS, pretty(client, unwrap(defaultsResponse).path("defaults"))));
		}

		JsonNode aliasesResponse = client.jsonOrNull("/" + EsClient.encode(entry.name()) + "/_alias");
		if (aliasesResponse != null) {
			JsonNode aliases = entry.kind() == IndexKind.DATA_STREAM
					? aliasesResponse
					: unwrap(aliasesResponse).path("aliases");
			files.add(new VirtualFile(ALIASES, pretty(client, aliases)));
		}

		if (entry.kind() == IndexKind.DATA_STREAM && entry.template() != null && !isCancelled(cancelled)) {
			JsonNode template = client.jsonOrNull("/_index_template/" + EsClient.encode(entry.template()));
			if (template != null) {
				JsonNode first = template.path("index_templates").path(0);
				files.add(new VirtualFile(INDEX_TEMPLATE, pretty(client, first.isMissingNode() ? template : first)));
			}
		}
		return new Result(files, fields);
	}

	/**
	 * Index-level responses are keyed by the concrete index name. With exactly one key the
	 * wrapper says nothing the folder name does not, so it goes; with several (a pattern
	 * or an alias over many indices) it stays, because then it is the information.
	 */
	static JsonNode unwrap(JsonNode response) {
		if (response.isObject() && response.size() == 1) {
			return response.properties().iterator().next().getValue();
		}
		return response;
	}

	private static String pretty(EsClient client, JsonNode node) {
		JsonNode value = node == null || node.isMissingNode() ? client.mapper().createObjectNode() : node;
		return client.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n";
	}

	private static boolean isCancelled(AtomicBoolean cancelled) {
		return cancelled != null && cancelled.get();
	}
}
