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
package dev.nuclr.plugin.core.panel.es.resource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.OpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

import dev.nuclr.platform.plugin.NuclrResource;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexEntry;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexKind;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;

/**
 * A node in the virtual tree. Always {@code path == null}, per the SDK contract for
 * remote resources. Files and documents carry their content, fetched when their folder
 * was listed, so opening, previewing and copying them needs no further round trip.
 *
 * <p>Not a Lombok {@code @Data} class: {@link NuclrResource} defines equality by
 * {@code uuid} alone, and a generated {@code equals} would shadow that.
 */
public final class EsResource extends NuclrResource {

	private static final long serialVersionUID = 1L;

	private final ResourceKind kind;
	private String profileId;
	private String indexName;
	private byte[] content;

	/** INDEX only: what the connection listing knew about it. Rebuilt from the cluster when absent. */
	private transient IndexEntry indexEntry;

	private EsResource(ResourceKind kind) {
		super(null);
		this.kind = kind;
	}

	public ResourceKind getKind() {
		return kind;
	}

	public String getProfileId() {
		return profileId;
	}

	public String getIndexName() {
		return indexName;
	}

	public IndexEntry getIndexEntry() {
		return indexEntry;
	}

	/** The file's text (FILE and DOC only). */
	public String getText() {
		return content == null ? null : new String(content, StandardCharsets.UTF_8);
	}

	@Override
	public InputStream openInputStream(OpenOption... options) throws Exception {
		if (content == null) {
			return super.openInputStream(options);
		}
		return new ByteArrayInputStream(content);
	}

	// ------------------------------------------------------------------
	// Factories
	// ------------------------------------------------------------------

	public static EsResource explorerRoot() {
		var r = new EsResource(ResourceKind.EXPLORER_ROOT);
		r.setUuid("es://");
		r.setFullPath("es://");
		r.setName("Elasticsearch Explorer");
		r.setFolder(true);
		return r;
	}

	public static EsResource connection(EsConnectionProfile profile) {
		var r = new EsResource(ResourceKind.CONNECTION);
		r.profileId = profile.getId();
		r.setUuid("es://" + profile.getId());
		r.setFullPath(profile.getName());
		r.setName(profile.getName());
		r.setFolder(true);
		r.getMetadata().put("Name", profile.getName());
		r.getMetadata().put("URL", profile.getDisplayTarget());
		return r;
	}

	public static EsResource index(String profileId, IndexEntry entry, String typeLabel) {
		var r = new EsResource(ResourceKind.INDEX);
		r.profileId = profileId;
		r.indexName = entry.name();
		r.indexEntry = entry;
		r.setUuid("es://" + profileId + "/" + entry.name());
		r.setFullPath(entry.name());
		r.setName(entry.name());
		r.setFolder(true);
		r.setLength(entry.storeBytes());
		r.getMetadata().put("Name", entry.name());
		r.getMetadata().put("Type", typeLabel);
		boolean closed = entry.kind() == IndexKind.INDEX && "close".equals(entry.status());
		r.getMetadata().put("Health", closed ? "closed" : entry.health());
		r.getMetadata().put("Docs", String.format(Locale.ROOT, "%,d", entry.docsCount()));
		r.getMetadata().put("Size", humanSize(entry.storeBytes()));
		r.getMetadata().put("Aliases", String.join(", ", entry.aliases()));
		return r;
	}

	/** An index known only by name, e.g. the {@code ..} entry above its files. */
	public static EsResource index(String profileId, String indexName, IndexEntry entryOrNull) {
		var r = new EsResource(ResourceKind.INDEX);
		r.profileId = profileId;
		r.indexName = indexName;
		r.indexEntry = entryOrNull;
		r.setUuid("es://" + profileId + "/" + indexName);
		r.setFullPath(indexName);
		r.setName(indexName);
		r.setFolder(true);
		return r;
	}

	public static EsResource docs(String profileId, String indexName) {
		var r = new EsResource(ResourceKind.DOCS);
		r.profileId = profileId;
		r.indexName = indexName;
		r.setUuid("es://" + profileId + "/" + indexName + "/docs");
		r.setFullPath(indexName + "/docs");
		r.setName("docs");
		r.setFolder(true);
		r.getMetadata().put("Name", "docs");
		return r;
	}

	public static EsResource file(String profileId, String indexName, String fileName, String text) {
		var r = new EsResource(ResourceKind.FILE);
		r.profileId = profileId;
		r.indexName = indexName;
		r.content = text.getBytes(StandardCharsets.UTF_8);
		r.setUuid("es://" + profileId + "/" + indexName + "/" + fileName);
		r.setFullPath(indexName + "/" + fileName);
		r.setName(fileName);
		r.setFolder(false);
		r.setLength(r.content.length);
		r.getMetadata().put("Name", fileName);
		r.getMetadata().put("Size", humanSize(r.content.length));
		return r;
	}

	/**
	 * A document. Its uuid carries the concrete index as well as the id: a data stream or
	 * alias spans several indices, and ids are only unique within one.
	 */
	public static EsResource doc(String profileId, String indexName, String concreteIndex, String id, String json,
			String timestamp) {
		return doc(profileId, indexName, concreteIndex, id, json, timestamp, docFileName(id));
	}

	/** A document under a name the caller chose, e.g. {@link #docFileName(String, String)} after a clash. */
	public static EsResource doc(String profileId, String indexName, String concreteIndex, String id, String json,
			String timestamp, String fileName) {
		var r = new EsResource(ResourceKind.DOC);
		r.profileId = profileId;
		r.indexName = indexName;
		r.content = json.getBytes(StandardCharsets.UTF_8);
		r.setUuid("es://" + profileId + "/" + indexName + "/docs/" + concreteIndex + "/" + id);
		r.setFullPath(indexName + "/docs/" + fileName);
		r.setName(fileName);
		r.setFolder(false);
		r.setLength(r.content.length);
		r.getMetadata().put("Name", fileName);
		r.getMetadata().put("Size", humanSize(r.content.length));
		r.getMetadata().put("Timestamp", timestamp == null ? "" : timestamp);
		r.getMetadata().put("Index", concreteIndex);
		return r;
	}

	public static EsResource limitMarker(String profileId, String indexName, String text) {
		var r = new EsResource(ResourceKind.LIMIT_MARKER);
		r.profileId = profileId;
		r.indexName = indexName;
		r.setUuid("es://" + profileId + "/" + indexName + "/docs/#limit");
		r.setFullPath("");
		r.setName(text);
		r.setFolder(false);
		r.setReadable(false);
		r.getMetadata().put("Name", text);
		return r;
	}

	/** The {@code ..} entry: {@code parent}'s identity under the name {@code ..}. */
	public static EsResource parentEntry(EsResource parent) {
		var r = new EsResource(parent.kind);
		r.profileId = parent.profileId;
		r.indexName = parent.indexName;
		r.indexEntry = parent.indexEntry;
		r.setUuid(parent.getUuid());
		r.setFullPath(parent.getFullPath());
		r.setName("..");
		r.setFolder(true);
		return r;
	}

	/** Characters of an id kept in its file name; a longer id is cut and hashed. */
	static final int MAX_NAME_CHARS = 120;

	private static final Pattern UNSAFE = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");
	/** Names Windows keeps for devices, with or without an extension. */
	private static final Pattern RESERVED = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])(\\..*)?");

	/**
	 * The file name of a document: its id plus {@code .json} when the id makes a valid
	 * file name as it is. Otherwise characters no file system takes become {@code _}, a
	 * long id is cut, and a hash of the real id is added ({@code a_b~1f3e9c2a.json}), so
	 * ids that differ only in those characters ({@code a/b}, {@code a:b}) still get
	 * different names. The uuid keeps the real id either way.
	 */
	public static String docFileName(String id) {
		String text = id == null ? "" : id;
		String safe = UNSAFE.matcher(text).replaceAll("_");
		boolean valid = safe.equals(text) && !safe.isBlank() && !safe.endsWith(".") && !safe.endsWith(" ")
				&& !RESERVED.matcher(safe).matches() && safe.length() <= MAX_NAME_CHARS;
		if (valid) {
			return safe + ".json";
		}
		String base = safe.length() > MAX_NAME_CHARS ? safe.substring(0, MAX_NAME_CHARS) : safe;
		return base.strip() + "~" + shortHash(text) + ".json";
	}

	/**
	 * A document's name when {@link #docFileName(String)} is already taken in the same
	 * listing: the same id in two backing indices of a data stream, or ids differing
	 * only in case, which a case-insensitive file system cannot tell apart.
	 */
	public static String docFileName(String concreteIndex, String id) {
		String plain = docFileName(id);
		return plain.substring(0, plain.length() - ".json".length()) + "~" + shortHash(concreteIndex + "/" + id)
				+ ".json";
	}

	/** The first 8 hex digits of the text's SHA-256: stable across runs and machines. */
	private static String shortHash(String text) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest, 0, 4);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	public static String humanSize(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		String[] units = { "KB", "MB", "GB", "TB", "PB" };
		double value = bytes;
		int unit = -1;
		while (value >= 1024 && unit < units.length - 1) {
			value /= 1024;
			unit++;
		}
		return String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
	}
}
