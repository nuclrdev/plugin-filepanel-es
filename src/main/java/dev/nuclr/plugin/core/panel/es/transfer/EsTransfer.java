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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionProfileStore;
import dev.nuclr.plugin.core.panel.es.connection.CredentialStore;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;
import lombok.extern.slf4j.Slf4j;

/**
 * This plugin's side of Commander's Configs > Export / Import, spoken over {@code act}
 * with plain maps (Commander's {@code TransferProtocol}; see
 * {@code commander/docs/settings-transfer-plan.md}, section 4). Saved connections are the
 * {@code connections} category.
 *
 * <p>The connection's one secret (password, API key or bearer token, keychain key = the
 * profile id) is only read on request. A snapshot strips user info and credential-like
 * query parameters out of the URL, and apply strips them again, so a crafted file cannot
 * put a password into {@code settings.json}. Apply never writes the keychain; a stripped
 * secret that fits the auth type goes back to Commander as a recovered secret.
 *
 * <p>Called off the EDT, on the instance Commander keeps for actions.
 */
@Slf4j
public final class EsTransfer {

	public static final String Describe = "transfer.describe";
	public static final String Snapshot = "transfer.snapshot";
	public static final String ReadSecrets = "transfer.readSecrets";
	public static final String FindEmbeddedSecrets = "transfer.findEmbeddedSecrets";
	public static final String Apply = "transfer.apply";
	public static final String Remove = "transfer.remove";

	static final int ProtocolVersion = 1;
	static final String Type = "connections";
	static final int SectionVersion = 1;

	// Field names, as they appear in the export file.
	static final String Name = "name";
	static final String Url = "url";
	static final String AuthTypeField = "authType";
	static final String Username = "username";
	static final String CaCertPath = "caCertPath";
	static final String TrustAllCertificates = "trustAllCertificates";
	static final String Secret = "secret";

	private final ConnectionProfileStore profiles;
	private final CredentialStore credentials;

	/** The rows of the last snapshot by row id, so an export reads secrets for exactly those. */
	private Map<String, EsConnectionProfile> lastSnapshot = Map.of();

	public EsTransfer(ConnectionProfileStore profiles, CredentialStore credentials) {
		this.profiles = profiles;
		this.credentials = credentials;
	}

	public static boolean handles(String action) {
		return switch (action) {
			case Describe, Snapshot, ReadSecrets, FindEmbeddedSecrets, Apply, Remove -> true;
			default -> false;
		};
	}

	/**
	 * Answer one transfer action into {@code data}. Throws on failure; Commander treats a
	 * throw as "the plugin failed" and, for apply, relies on the store being unchanged.
	 */
	public void handle(String action, Map<String, Object> data) {
		if (!(data.get("transfer.protocol") instanceof Integer version) || version != ProtocolVersion) {
			return; // a protocol this build does not speak: do not take part
		}
		if (!Describe.equals(action) && !Type.equals(data.get("type"))) {
			return;
		}
		switch (action) {
			case Describe -> data.put("transfer.providers", List.of(describe()));
			case Snapshot -> data.put("rows", snapshot());
			case ReadSecrets -> data.put("secrets", readSecrets(String.valueOf(data.get("rowId"))));
			case FindEmbeddedSecrets -> data.put("fieldNames", findEmbeddedSecrets(strings(data.get("fields"))));
			case Apply -> {
				Map<String, Object> recovered = apply(items(data.get("items")));
				if (!recovered.isEmpty()) {
					data.put("recoveredSecrets", recovered);
				}
			}
			case Remove -> remove(ids(data.get("ids")));
			default -> {
			}
		}
	}

	static Map<String, Object> describe() {
		var fields = new ArrayList<Map<String, Object>>();
		fields.add(field(Name, "PLAIN"));
		fields.add(field(Url, "ROUTING"));
		fields.add(field(AuthTypeField, "PLAIN"));
		fields.add(field(Username, "PLAIN"));
		fields.add(field(CaCertPath, "PATH"));
		// Turning certificate checks off lets anyone on the path receive the secret.
		fields.add(field(TrustAllCertificates, "ROUTING"));
		fields.add(Map.of("name", Secret, "kind", "SECRET", "credentialSuffix", ""));
		return Map.of("type", Type, "version", SectionVersion, "title", "Elasticsearch", "fields", fields);
	}

	List<Map<String, Object>> snapshot() {
		var rows = new ArrayList<Map<String, Object>>();
		var byRow = new HashMap<String, EsConnectionProfile>();
		int index = 0;
		for (EsConnectionProfile profile : profiles.loadAll()) {
			index++;
			// An entry saved without an id keeps a row of its own; it just has no stored secret.
			String rowId = profile.getId() != null && !profile.getId().isBlank() ? profile.getId() : "#" + index;
			byRow.put(rowId, profile);
			var row = new HashMap<String, Object>();
			row.put("rowId", rowId);
			row.put("label", profile.getName() == null || profile.getName().isBlank() ? rowId : profile.getName());
			row.put("fields", fields(profile));
			row.put("hasSecrets", !secrets(profile).isEmpty());
			rows.add(row);
		}
		lastSnapshot = byRow;
		return rows;
	}

	Map<String, String> readSecrets(String rowId) {
		EsConnectionProfile profile = lastSnapshot.get(rowId);
		if (profile == null && !rowId.startsWith("#")) {
			profile = profiles.loadAll().stream().filter(p -> rowId.equals(p.getId())).findFirst().orElse(null);
		}
		return profile == null ? Map.of() : secrets(profile);
	}

	static List<String> findEmbeddedSecrets(Map<String, String> fields) {
		return EsUrlSecrets.split(fields.get(Url)).hasSecrets() ? List.of(Url) : List.of();
	}

	/** Add every item under its given id in one write; return the URL secrets stripped on the way. */
	Map<String, Object> apply(List<Map<String, Object>> items) {
		var added = new ArrayList<EsConnectionProfile>();
		var recovered = new LinkedHashMap<String, Object>();
		for (Map<String, Object> item : items) {
			if (!(item.get("newId") instanceof String id) || id.isBlank()) {
				throw new IllegalArgumentException("An imported connection has no id");
			}
			Map<String, String> fields = strings(item.get("fields"));

			AuthType authType = authType(fields.get(AuthTypeField));
			String username = fields.get(Username);
			EsUrlSecrets.Split url = EsUrlSecrets.split(fields.get(Url));
			String secret = url.secretFor(authType);
			if (secret != null) {
				recovered.put(id, Map.of(Secret, secret));
				if ((username == null || username.isBlank()) && url.user() != null && !url.user().isBlank()) {
					username = url.user(); // the recovered password belongs to this user
				}
			}
			added.add(EsConnectionProfile.builder()
					.id(id)
					.name(blankTo(fields.get(Name), "Imported connection"))
					.url(url.url())
					.authType(authType)
					.username(username)
					.caCertPath(fields.get(CaCertPath))
					.trustAllCertificates(Boolean.parseBoolean(fields.get(TrustAllCertificates)))
					.build());
		}
		profiles.addAll(added);
		return recovered;
	}

	void remove(List<String> ids) {
		profiles.removeAll(new HashSet<>(ids));
	}

	/** A profile's non-secret fields, with the URL stripped of anything secret. */
	static Map<String, Object> fields(EsConnectionProfile profile) {
		var fields = new LinkedHashMap<String, Object>();
		put(fields, Name, profile.getName());
		put(fields, Url, EsUrlSecrets.split(profile.getUrl()).url());
		put(fields, AuthTypeField, profile.getAuthType() == null ? null : profile.getAuthType().name());
		put(fields, Username, profile.getUsername());
		put(fields, CaCertPath, profile.getCaCertPath());
		fields.put(TrustAllCertificates, String.valueOf(profile.isTrustAllCertificates()));
		return fields;
	}

	/**
	 * The connection's secret: what the keychain holds under its id, or else one left in a
	 * URL saved with it, when it fits the auth type.
	 */
	private Map<String, String> secrets(EsConnectionProfile profile) {
		String id = profile.getId();
		String secret = id != null && !id.isBlank() ? credentials.loadPassword(id) : null;
		if (secret == null || secret.isBlank()) {
			secret = EsUrlSecrets.split(profile.getUrl()).secretFor(profile.getAuthType());
		}
		return secret == null || secret.isBlank() ? Map.of() : Map.of(Secret, secret);
	}

	private static AuthType authType(String value) {
		if (value == null || value.isBlank()) {
			return AuthType.NONE;
		}
		try {
			return AuthType.valueOf(value.trim());
		} catch (IllegalArgumentException e) {
			log.warn("An imported Elasticsearch connection has an unknown auth type {}; using none", value);
			return AuthType.NONE;
		}
	}

	private static Map<String, Object> field(String name, String kind) {
		return Map.of("name", name, "kind", kind);
	}

	private static void put(Map<String, Object> fields, String name, String value) {
		if (value != null && !value.isBlank()) {
			fields.put(name, value);
		}
	}

	private static String blankTo(String value, String fallback) {
		return value == null || value.isBlank() ? fallback : value;
	}

	private static Map<String, String> strings(Object raw) {
		var map = new HashMap<String, String>();
		if (raw instanceof Map<?, ?> values) {
			values.forEach((key, value) -> {
				if (key instanceof String name && value instanceof String text) {
					map.put(name, text);
				}
			});
		}
		return map;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> items(Object raw) {
		var items = new ArrayList<Map<String, Object>>();
		if (raw instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> map) {
					items.add((Map<String, Object>) map);
				}
			}
		}
		return items;
	}

	private static List<String> ids(Object raw) {
		var ids = new ArrayList<String>();
		if (raw instanceof List<?> list) {
			for (Object id : list) {
				if (id instanceof String text) {
					ids.add(text);
				}
			}
		}
		return ids;
	}

	/** Field names, for tests. */
	static Set<String> fieldNames() {
		var names = new HashSet<String>();
		for (Object field : (List<?>) describe().get("fields")) {
			names.add((String) ((Map<?, ?>) field).get("name"));
		}
		return names;
	}
}
