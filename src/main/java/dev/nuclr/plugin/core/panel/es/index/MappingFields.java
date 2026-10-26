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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * Flattens an index mapping into one row per field, which is what people actually want
 * from a mapping: deeply nested {@code properties} are hard to read as JSON, and a flat
 * list opens as a sortable table in the CSV quick viewer.
 */
public final class MappingFields {

	/** One field. {@code index} and {@code docValues} are blank when the mapping leaves them at the default. */
	public record Field(String path, String type, String analyzer, String index, String docValues) {
	}

	private static final List<String> HEADER = List.of("field", "type", "analyzer", "index", "doc_values");

	private MappingFields() {
	}

	/** @param mappings the {@code mappings} object of a {@code GET /<index>/_mapping} response */
	public static List<Field> flatten(JsonNode mappings) {
		var out = new ArrayList<Field>();
		if (mappings == null || mappings.isMissingNode()) {
			return out;
		}
		walk(mappings.path("properties"), "", out);
		for (Map.Entry<String, JsonNode> runtime : mappings.path("runtime").properties()) {
			out.add(new Field(runtime.getKey(), runtime.getValue().path("type").asString("") + " (runtime)", "", "",
					""));
		}
		return out;
	}

	private static void walk(JsonNode properties, String prefix, List<Field> out) {
		for (Map.Entry<String, JsonNode> entry : properties.properties()) {
			String path = prefix + entry.getKey();
			JsonNode def = entry.getValue();
			boolean hasChildren = def.has("properties");
			String type = def.path("type").asString(hasChildren ? "object" : "");
			out.add(new Field(path, type, def.path("analyzer").asString(""), flag(def.path("index")),
					flag(def.path("doc_values"))));
			if (hasChildren) {
				walk(def.path("properties"), path + ".", out);
			}
			// Multi-fields: "title" indexed again as "title.keyword", and so on.
			for (Map.Entry<String, JsonNode> sub : def.path("fields").properties()) {
				JsonNode subDef = sub.getValue();
				out.add(new Field(path + "." + sub.getKey(), subDef.path("type").asString(""),
						subDef.path("analyzer").asString(""), flag(subDef.path("index")),
						flag(subDef.path("doc_values"))));
			}
		}
	}

	private static String flag(JsonNode node) {
		return node.isMissingNode() || node.isNull() ? "" : node.asString();
	}

	/**
	 * The field a "latest documents" listing should sort by: {@code @timestamp} when it is
	 * a date, else {@code timestamp}, else the first top-level date field, else none.
	 */
	public static String timeField(List<Field> fields) {
		for (String preferred : List.of("@timestamp", "timestamp")) {
			for (Field f : fields) {
				if (f.path().equals(preferred) && isDate(f.type())) {
					return f.path();
				}
			}
		}
		for (Field f : fields) {
			if (!f.path().contains(".") && isDate(f.type())) {
				return f.path();
			}
		}
		return null;
	}

	private static boolean isDate(String type) {
		return "date".equals(type) || "date_nanos".equals(type);
	}

	public static String toCsv(List<Field> fields) {
		var sb = new StringBuilder();
		appendRow(sb, HEADER);
		for (Field f : fields) {
			appendRow(sb, List.of(f.path(), f.type(), f.analyzer(), f.index(), f.docValues()));
		}
		return sb.toString();
	}

	private static void appendRow(StringBuilder sb, List<String> cells) {
		for (int i = 0; i < cells.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			String cell = cells.get(i) == null ? "" : cells.get(i);
			if (cell.contains(",") || cell.contains("\"") || cell.contains("\n") || cell.contains("\r")) {
				sb.append('"').append(cell.replace("\"", "\"\"")).append('"');
			} else {
				sb.append(cell);
			}
		}
		sb.append("\r\n");
	}
}
