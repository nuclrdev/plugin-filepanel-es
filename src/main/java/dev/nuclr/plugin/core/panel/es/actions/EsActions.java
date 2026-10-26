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
package dev.nuclr.plugin.core.panel.es.actions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.nuclr.platform.plugin.NuclrPluginCallback;
import dev.nuclr.plugin.core.panel.es.client.EsClient;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexEntry;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexKind;
import dev.nuclr.plugin.core.panel.es.client.EsHttpException;
import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionProfileStore;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;
import dev.nuclr.plugin.core.panel.es.index.MappingFields;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs the actions this plugin declares in {@code actions.json}: listing saved
 * connections and indices, reading a mapping, counting and searching documents.
 *
 * <p>Every action is a read. The requests are built here, always {@code GET} or a
 * {@code POST} to {@code _search} / {@code _count}, and the transport's read-only guard
 * checks each one again, so no argument can turn a call into a write.
 *
 * <p>Actions need no pane, selection or open resource, so they behave the same on the
 * headless plugin instance the commander keeps for them.
 *
 * <p>Error messages go back to whoever asked - often an agent - so they say what to
 * do next, not just what went wrong.
 *
 * <p>This class is the only place the plugin uses SDK API newer than its manifest's
 * {@code platformSdkVersion} ({@code onResult}); only Commanders that have that API
 * run actions.
 */
@Slf4j
public final class EsActions {

	/** Connects a saved profile. Production shares the plugin instance's registry and secret prompt. */
	@FunctionalInterface
	public interface Opener {

		/**
		 * @param profile the saved connection
		 * @return the client, or {@code null} if the user dismissed the secret prompt
		 * @throws Exception if the cluster cannot be reached or refuses the credentials
		 */
		EsClient open(EsConnectionProfile profile) throws Exception;
	}

	public static final String CONNECTIONS_LIST = "es.connections.list";
	public static final String INDICES_LIST = "es.indices.list";
	public static final String MAPPING = "es.mapping";
	public static final String COUNT = "es.count";
	public static final String SEARCH = "es.search";

	/** Every action id this class handles; must match actions.json exactly. */
	public static final Set<String> IDS = Set.of(CONNECTIONS_LIST, INDICES_LIST, MAPPING, COUNT, SEARCH);

	static final int DEFAULT_INDEX_LIMIT = 500;
	static final int MAX_INDEX_LIMIT = 5000;
	static final int DEFAULT_SIZE = 20;
	static final int MAX_SIZE = 1000;
	/** Elasticsearch's own default for index.max_result_window. */
	static final int MAX_FROM = 10_000;
	/** Concrete index names listed in an es.mapping result; a wide pattern can match thousands. */
	static final int MAX_LISTED_INDICES = 50;
	/** Rough budget for the hits of one search, as JSON text; hits past it are dropped, with truncated set. */
	static final int MAX_HITS_CHARS = 1_000_000;
	/** Budget for the aggregations of one search. */
	static final int MAX_AGGREGATIONS_CHARS = 200_000;

	private static final long POLL_MILLIS = 250;

	private final ConnectionProfileStore store;
	private final Opener opener;
	private final Consumer<String> forget;
	private final ObjectMapper mapper = new ObjectMapper();

	/**
	 * @param store  where saved connection profiles are read from
	 * @param opener connects a profile
	 * @param forget drops a profile's client after the cluster refused its credentials, so
	 *               the next call connects (and asks) afresh
	 */
	public EsActions(ConnectionProfileStore store, Opener opener, Consumer<String> forget) {
		this.store = store;
		this.opener = opener;
		this.forget = forget;
	}

	/**
	 * @param actionType the action id passed to {@code act}
	 * @return {@code true} if {@link #run} handles it
	 */
	public static boolean handles(String actionType) {
		return actionType != null && IDS.contains(actionType);
	}

	/**
	 * Run an action and report through the callback: {@code onResult} then
	 * {@code onComplete} on success, {@code onError} otherwise.
	 *
	 * @param id       the action id
	 * @param args     the arguments, already validated against the action's schema
	 * @param callback progress, result and cancellation
	 */
	public void run(String id, Map<String, Object> args, NuclrPluginCallback callback) {
		Map<String, Object> arguments = args == null ? Map.of() : args;
		try {
			Map<String, Object> result = switch (id) {
				case CONNECTIONS_LIST -> connectionsList();
				case INDICES_LIST -> indicesList(arguments, callback);
				case MAPPING -> mapping(arguments, callback);
				case COUNT -> count(arguments, callback);
				case SEARCH -> search(arguments, callback);
				default -> throw new ActionException("Unknown action '" + id + "'.");
			};
			callback.onResult(result);
			callback.onComplete();
		} catch (ActionException e) {
			callback.onError(e.getMessage(), e);
		} catch (Exception e) {
			log.warn("Action {} failed: {}", id, e.toString());
			callback.onError(id + " failed: " + describe(e), e);
		}
	}

	// =========================================================================
	// es.connections.list
	// =========================================================================

	private Map<String, Object> connectionsList() {
		var connections = new ArrayList<Map<String, Object>>();
		for (EsConnectionProfile profile : store.loadAll()) {
			var connection = new LinkedHashMap<String, Object>();
			connection.put("id", profile.getId());
			connection.put("name", profile.getName());
			connection.put("url", profile.getEffectiveUrl());
			AuthType auth = profile.getAuthType() == null ? AuthType.NONE : profile.getAuthType();
			connection.put("auth", auth.name().toLowerCase(Locale.ROOT));
			connection.put("username", blankToNull(profile.getUsername()));
			connections.add(connection);
		}
		connections.sort((a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
		return Map.of("connections", connections);
	}

	// =========================================================================
	// es.indices.list
	// =========================================================================

	private Map<String, Object> indicesList(Map<String, Object> args, NuclrPluginCallback callback) throws Exception {
		EsConnectionProfile profile = profile(text(args, "connection", true));
		String nameLike = text(args, "nameLike", false);
		int limit = integer(args, "limit", DEFAULT_INDEX_LIMIT, 1, MAX_INDEX_LIMIT);
		Pattern pattern = nameLike == null ? null : wildcard(nameLike);

		List<IndexEntry> entries = call(profile, callback, EsClient::indices);
		var indices = new ArrayList<Map<String, Object>>();
		for (IndexEntry entry : entries) {
			if (pattern != null && !pattern.matcher(entry.name()).matches()) {
				continue;
			}
			var index = new LinkedHashMap<String, Object>();
			index.put("name", entry.name());
			index.put("type", entry.kind() == IndexKind.DATA_STREAM ? "data_stream" : "index");
			index.put("health", blankToNull(entry.health()));
			index.put("status", blankToNull(entry.status()));
			index.put("docs", entry.docsCount());
			index.put("sizeBytes", entry.storeBytes());
			index.put("aliases", entry.aliases());
			indices.add(index);
		}
		int total = indices.size();
		boolean truncated = total > limit;
		var result = new LinkedHashMap<String, Object>();
		result.put("indices", truncated ? new ArrayList<>(indices.subList(0, limit)) : indices);
		result.put("total", total);
		result.put("truncated", truncated);
		return result;
	}

	/** A {@code *} pattern, matched ignoring case, as a regex. */
	static Pattern wildcard(String glob) {
		String regex = Pattern.compile("\\*").splitAsStream(glob).map(Pattern::quote)
				.collect(Collectors.joining(".*"));
		if (glob.endsWith("*")) {
			regex += ".*";
		}
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	}

	// =========================================================================
	// es.mapping
	// =========================================================================

	private Map<String, Object> mapping(Map<String, Object> args, NuclrPluginCallback callback) throws Exception {
		EsConnectionProfile profile = profile(text(args, "connection", true));
		String target = text(args, "index", true);
		boolean raw = flag(args, "raw", false);

		JsonNode root = call(profile, callback, client -> client.json("/" + EsClient.encodeTargets(target) + "/_mapping"));
		var concrete = new ArrayList<String>();
		root.properties().forEach(entry -> concrete.add(entry.getKey()));
		if (concrete.isEmpty()) {
			throw new ActionException("'" + target + "' matches no index in " + profile.getName()
					+ ". Use es.indices.list to see what there is.");
		}

		// An alias, data stream or pattern covers several indices: one row per field, with
		// everything each index says about it, so a disagreement shows instead of hiding.
		var merged = new LinkedHashMap<String, MergedField>();
		for (String index : concrete) {
			for (MappingFields.Field field : MappingFields.flatten(root.path(index).path("mappings"))) {
				merged.computeIfAbsent(field.path(), MergedField::new).add(field);
			}
		}
		var fields = new ArrayList<Map<String, Object>>();
		var conflicts = new ArrayList<String>();
		var timeCandidates = new ArrayList<MappingFields.Field>();
		for (MergedField field : merged.values()) {
			var row = new LinkedHashMap<String, Object>();
			row.put("field", field.path);
			row.put("type", String.join(" | ", field.types));
			if (!field.analyzers.isEmpty()) {
				row.put("analyzer", String.join(" | ", field.analyzers));
			}
			// Conservative: false as soon as one index says so, since a query or sort on
			// the whole target then fails or misses documents there.
			if (field.notIndexed > 0) {
				row.put("indexed", false);
			}
			if (field.noDocValues > 0) {
				row.put("docValues", false);
			}
			fields.add(row);
			if (field.conflicting()) {
				conflicts.add(field.path);
			}
			timeCandidates.add(new MappingFields.Field(field.path, field.sortableDate() ? "date" : "", "", "", ""));
		}

		var result = new LinkedHashMap<String, Object>();
		result.put("index", target);
		result.put("indexCount", concrete.size());
		result.put("indices", concrete.size() > MAX_LISTED_INDICES ? concrete.subList(0, MAX_LISTED_INDICES) : concrete);
		result.put("timeField", MappingFields.timeField(timeCandidates));
		result.put("fields", fields);
		result.put("conflicts", conflicts);
		if (raw) {
			// The newest index answers for the whole target, as the panel's _mapping.json does.
			String newest = concrete.stream().sorted().reduce((a, b) -> b).orElseThrow();
			result.put("rawFrom", newest);
			result.put("raw", plain(root.path(newest).path("mappings")));
		}
		return result;
	}

	/** One field as all the indices of a target map it. */
	private static final class MergedField {

		final String path;
		final Set<String> types = new LinkedHashSet<>();
		final Set<String> analyzers = new LinkedHashSet<>();
		int seen;
		int notIndexed;
		int noDocValues;
		/** Indices that map the field but leave its analyzer at the default. */
		int defaultAnalyzer;

		MergedField(String path) {
			this.path = path;
		}

		void add(MappingFields.Field field) {
			seen++;
			types.add(field.type());
			if (field.analyzer().isBlank()) {
				defaultAnalyzer++;
			} else {
				analyzers.add(field.analyzer());
			}
			if ("false".equals(field.index())) {
				notIndexed++;
			}
			if ("false".equals(field.docValues())) {
				noDocValues++;
			}
		}

		/** Whether the indices disagree on anything a query depends on. */
		boolean conflicting() {
			return types.size() > 1 || analyzers.size() > 1 || !analyzers.isEmpty() && defaultAnalyzer > 0
					|| notIndexed > 0 && notIndexed < seen || noDocValues > 0 && noDocValues < seen;
		}

		/** A date everywhere it is mapped, with doc values everywhere: safe to sort the target by. */
		boolean sortableDate() {
			return noDocValues == 0 && !types.isEmpty()
					&& types.stream().allMatch(type -> "date".equals(type) || "date_nanos".equals(type));
		}
	}

	// =========================================================================
	// es.count
	// =========================================================================

	private Map<String, Object> count(Map<String, Object> args, NuclrPluginCallback callback) throws Exception {
		EsConnectionProfile profile = profile(text(args, "connection", true));
		String target = text(args, "index", true);
		Map<String, Object> query = object(args, "query");

		ObjectNode body = mapper.createObjectNode();
		if (!query.isEmpty()) {
			body.set("query", mapper.valueToTree(query));
		}
		JsonNode root = call(profile, callback,
				client -> client.post("/" + EsClient.encodeTargets(target) + "/_count", body));
		var result = new LinkedHashMap<String, Object>();
		result.put("index", target);
		result.put("count", root.path("count").asLong());
		return result;
	}

	// =========================================================================
	// es.search
	// =========================================================================

	private Map<String, Object> search(Map<String, Object> args, NuclrPluginCallback callback) throws Exception {
		EsConnectionProfile profile = profile(text(args, "connection", true));
		String target = text(args, "index", true);
		Map<String, Object> query = object(args, "query");
		Map<String, Object> aggs = object(args, "aggs");
		List<Object> sort = list(args, "sort");
		List<String> fields = strings(args, "fields");
		List<Object> searchAfter = list(args, "searchAfter");
		int size = integer(args, "size", DEFAULT_SIZE, 0, MAX_SIZE);
		int from = integer(args, "from", 0, 0, MAX_FROM);
		boolean exactTotal = flag(args, "exactTotal", false);

		ObjectNode body = mapper.createObjectNode();
		body.put("size", size);
		if (from > 0) {
			body.put("from", from);
		}
		if (!query.isEmpty()) {
			body.set("query", mapper.valueToTree(query));
		}
		if (!sort.isEmpty()) {
			body.set("sort", mapper.valueToTree(sort));
		}
		if (!searchAfter.isEmpty()) {
			if (sort.isEmpty()) {
				throw new ActionException("Argument 'searchAfter' needs 'sort': pass the same sort as the search the "
						+ "values came from.");
			}
			body.set("search_after", mapper.valueToTree(searchAfter));
		}
		if (!fields.isEmpty()) {
			body.set("_source", mapper.valueToTree(fields));
		}
		if (!aggs.isEmpty()) {
			body.set("aggs", mapper.valueToTree(aggs));
		}
		if (exactTotal) {
			body.put("track_total_hits", true);
		}

		JsonNode root = call(profile, callback,
				client -> client.post("/" + EsClient.encodeTargets(target) + "/_search", body));

		JsonNode total = root.path("hits").path("total");
		var hits = new ArrayList<Map<String, Object>>();
		long budget = MAX_HITS_CHARS;
		boolean truncated = false;
		for (JsonNode hit : root.path("hits").path("hits")) {
			checkCancelled(callback);
			var row = new LinkedHashMap<String, Object>();
			row.put("index", hit.path("_index").asString(""));
			row.put("id", hit.path("_id").asString(""));
			if (hit.path("_score").isNumber()) {
				row.put("score", hit.path("_score").asDouble());
			}
			row.put("source", plain(hit.path("_source")));
			if (hit.has("sort")) {
				row.put("sort", plain(hit.path("sort")));
			}
			if (hit.has("highlight")) {
				row.put("highlight", plain(hit.path("highlight")));
			}
			int length = mapper.writeValueAsString(hit).length();
			if (length > budget) {
				// Stop at the first hit that does not fit. When not even one does, say so
				// with a stand-in that keeps its identity and sort values (for paging on)
				// but leaves out its source.
				truncated = true;
				if (hits.isEmpty()) {
					row.remove("source");
					row.remove("highlight");
					row.put("sourceLeftOut", length + " characters; ask for fewer 'fields'");
					hits.add(row);
				}
				break;
			}
			budget -= length;
			hits.add(row);
		}

		var result = new LinkedHashMap<String, Object>();
		result.put("index", target);
		result.put("total", total.isNumber() ? total.asLong() : total.path("value").asLong(0));
		result.put("totalIsLowerBound", "gte".equals(total.path("relation").asString("")));
		result.put("hits", hits);
		result.put("truncated", truncated);
		if (root.has("aggregations")) {
			String text = mapper.writeValueAsString(root.path("aggregations"));
			result.put("aggregations", text.length() <= MAX_AGGREGATIONS_CHARS ? plain(root.path("aggregations"))
					: Map.of("leftOut", text.length() + " characters of aggregations; ask for fewer buckets"));
		}
		result.put("tookMillis", root.path("took").asLong());
		if (root.path("timed_out").asBoolean(false)) {
			result.put("timedOut", true);
		}
		return result;
	}

	// =========================================================================
	// Connections and calls
	// =========================================================================

	@FunctionalInterface
	private interface ClientWork<T> {
		T run(EsClient client) throws Exception;
	}

	/**
	 * Run {@code work} against the profile's cluster on a thread of its own, so a Cancel
	 * from the caller is answered at once; the abandoned request is interrupted.
	 */
	private <T> T call(EsConnectionProfile profile, NuclrPluginCallback callback, ClientWork<T> work)
			throws Exception {
		EsClient client = connect(profile);
		checkCancelled(callback);
		var task = new FutureTask<T>(() -> work.run(client));
		Thread.ofVirtual().name("es-action").start(task);
		while (true) {
			try {
				return task.get(POLL_MILLIS, TimeUnit.MILLISECONDS);
			} catch (TimeoutException e) {
				if (callback.isCancelled()) {
					task.cancel(true);
					throw new ActionException("Cancelled.");
				}
			} catch (ExecutionException e) {
				Throwable cause = e.getCause();
				if (cause instanceof EsHttpException http) {
					if (http.isUnauthorized()) {
						forget.accept(profile.getId());
					}
					throw new ActionException(profile.getName() + ": " + describe(http), http);
				}
				throw cause instanceof Exception ex ? ex : e;
			}
		}
	}

	private EsClient connect(EsConnectionProfile profile) throws ActionException {
		EsClient client;
		try {
			client = opener.open(profile);
		} catch (Exception e) {
			throw new ActionException("Cannot connect to " + profile.getName() + ": " + describe(e), e);
		}
		if (client == null) {
			throw new ActionException("Not connected to " + profile.getName() + ": it needs a password, API key or "
					+ "token, none is stored and the prompt was dismissed. Ask the user to enter it, or to open the "
					+ "connection once in the Elasticsearch panel with 'Remember' ticked.");
		}
		return client;
	}

	/** Find a saved connection by id, or by name ignoring case. */
	EsConnectionProfile profile(String reference) throws ActionException {
		List<EsConnectionProfile> profiles = store.loadAll();
		for (EsConnectionProfile profile : profiles) {
			if (reference.equals(profile.getId())) {
				return profile;
			}
		}
		List<EsConnectionProfile> byName = profiles.stream()
				.filter(profile -> reference.equalsIgnoreCase(profile.getName()))
				.toList();
		if (byName.size() == 1) {
			return byName.get(0);
		}
		String names = profiles.stream().map(EsConnectionProfile::getName).collect(Collectors.joining(", "));
		if (byName.isEmpty()) {
			throw new ActionException("No saved connection '" + reference + "'. Saved connections: "
					+ (names.isEmpty() ? "none - ask the user to add one in the Elasticsearch panel (F7)." : names + "."));
		}
		throw new ActionException("'" + reference + "' matches " + byName.size()
				+ " saved connections; use the id from es.connections.list instead.");
	}

	// =========================================================================
	// Shared helpers
	// =========================================================================

	/** A JSON tree as plain maps, lists and values, the shape an action result carries. */
	private Object plain(JsonNode node) {
		return node == null || node.isMissingNode() ? null : mapper.treeToValue(node, Object.class);
	}

	private static void putIfSet(Map<String, Object> map, String key, String value) {
		if (value != null && !value.isBlank()) {
			map.put(key, value);
		}
	}

	private static void checkCancelled(NuclrPluginCallback callback) throws ActionException {
		if (callback.isCancelled()) {
			throw new ActionException("Cancelled.");
		}
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text;
	}

	private static String describe(Throwable e) {
		String message = e.getMessage();
		return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
	}

	static String text(Map<String, Object> args, String name, boolean required) throws ActionException {
		Object value = args.get(name);
		if (value instanceof String text && !text.isBlank()) {
			return text;
		}
		if (value != null && !(value instanceof String)) {
			throw new ActionException("Argument '" + name + "' must be a string.");
		}
		if (required) {
			throw new ActionException("Missing argument '" + name + "'.");
		}
		return null;
	}

	static int integer(Map<String, Object> args, String name, int defaultValue, int min, int max)
			throws ActionException {
		Object value = args.get(name);
		if (value == null) {
			return defaultValue;
		}
		if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) {
			throw new ActionException("Argument '" + name + "' must be a whole number.");
		}
		long whole = number.longValue();
		if (whole < min || whole > max) {
			throw new ActionException("Argument '" + name + "' must be between " + min + " and " + max + ".");
		}
		return (int) whole;
	}

	static boolean flag(Map<String, Object> args, String name, boolean defaultValue) throws ActionException {
		Object value = args.get(name);
		if (value == null) {
			return defaultValue;
		}
		if (!(value instanceof Boolean bool)) {
			throw new ActionException("Argument '" + name + "' must be true or false.");
		}
		return bool;
	}

	static List<String> strings(Map<String, Object> args, String name) throws ActionException {
		Object value = args.get(name);
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list) || list.stream().anyMatch(item -> !(item instanceof String s) || s.isBlank())) {
			throw new ActionException("Argument '" + name + "' must be a list of field names.");
		}
		return list.stream().map(String.class::cast).toList();
	}

	@SuppressWarnings("unchecked")
	static List<Object> list(Map<String, Object> args, String name) throws ActionException {
		Object value = args.get(name);
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list)) {
			throw new ActionException("Argument '" + name + "' must be an array.");
		}
		return (List<Object>) list;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> object(Map<String, Object> args, String name) throws ActionException {
		Object value = args.get(name);
		if (value == null) {
			return Map.of();
		}
		if (!(value instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(key -> !(key instanceof String))) {
			throw new ActionException("Argument '" + name + "' must be an object.");
		}
		return (Map<String, Object>) map;
	}

	/** A failure whose message is meant for the caller as it stands. */
	static final class ActionException extends Exception {

		private static final long serialVersionUID = 1L;

		ActionException(String message) {
			super(message);
		}

		ActionException(String message, Throwable cause) {
			super(message, cause);
		}
	}
}
