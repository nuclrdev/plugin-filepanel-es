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

import static dev.nuclr.plugin.core.panel.es.Messages.tr;

import java.awt.BorderLayout;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;

import dev.nuclr.platform.plugin.BaseNuclrPlugin;
import dev.nuclr.platform.plugin.FilePanelNuclrPlugin;
import dev.nuclr.platform.plugin.NuclrContextMenuItem;
import dev.nuclr.platform.plugin.NuclrMenuResource;
import dev.nuclr.platform.plugin.NuclrPluginCallback;
import dev.nuclr.platform.plugin.NuclrPluginContext;
import dev.nuclr.platform.plugin.NuclrResource;
import dev.nuclr.platform.plugin.QuickViewNuclrPlugin;
import dev.nuclr.plugin.core.panel.es.actions.EsActions;
import dev.nuclr.plugin.core.panel.es.client.EsClient;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexEntry;
import dev.nuclr.plugin.core.panel.es.client.EsClient.IndexKind;
import dev.nuclr.plugin.core.panel.es.client.EsHttpException;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionProfileStore;
import dev.nuclr.plugin.core.panel.es.connection.ConnectionRegistry;
import dev.nuclr.plugin.core.panel.es.connection.CredentialStore;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;
import dev.nuclr.plugin.core.panel.es.index.IndexFiles;
import dev.nuclr.plugin.core.panel.es.index.MappingFields;
import dev.nuclr.plugin.core.panel.es.panel.ConnectionEditorDialog;
import dev.nuclr.plugin.core.panel.es.resource.EsResource;
import dev.nuclr.plugin.core.panel.es.resource.ResourceKind;
import dev.nuclr.plugin.core.panel.es.transfer.EsTransfer;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

/**
 * Browses an Elasticsearch or OpenSearch cluster as a read-only virtual filesystem:
 * {@code Explorer root -> Connection -> Index / data stream -> files and docs/}.
 *
 * <p>Like every {@link FilePanelNuclrPlugin}, this is a data and behaviour provider; the
 * host owns the table. The only Swing this plugin owns is its modal dialogs.
 */
@Slf4j
public final class EsFilePanelPlugin implements FilePanelNuclrPlugin {

	/** Documents shown in a {@code docs/} folder. It is a peek at the newest data, not a way to page an index. */
	static final int DOC_CAP = 500;

	private static final String ActionNewConnection = "es.newConnection";
	private static final String ActionEditConnection = "es.editConnection";
	private static final String ActionDeleteConnection = "es.deleteConnection";
	private static final String ActionDisconnect = "es.disconnect";
	/** Must match Commander's F5 action protocol value (see {@code LocalFileSystemPlugin}). */
	private static final String ActionCopy = "filepanel.copy";
	private static final String ActionAcceptCopy = "accept.copy";

	/** Event-type prefix the commander parses into one of its own sort comparators. */
	private static final String SortEventPrefix = "filepanel.sort:";

	/** The user dismissed the secret prompt; the listing simply comes back empty. */
	private static final class ConnectCancelled extends Exception {

		private static final long serialVersionUID = 1L;

		ConnectCancelled() {
			super("cancelled", null, false, false);
		}
	}

	private record SecretPrompt(String secret, boolean remember) {
	}

	private final String uuid = UUID.randomUUID().toString();
	private final ConnectionRegistry.TransportFactory transportFactory;
	/** Index uuid to the field its docs listing sorts by; filled when the index folder is opened. */
	private final Map<String, String> timeFieldByIndex = new ConcurrentHashMap<>();

	private NuclrPluginContext context;
	private ConnectionProfileStore profileStore;
	private CredentialStore credentialStore;
	private ConnectionRegistry connectionRegistry;
	private EsActions actions;
	private EsTransfer transfer;

	private volatile boolean focused;
	private volatile EsResource currentResource;

	public EsFilePanelPlugin() {
		this(null);
	}

	/** For tests: every connection is made through {@code transportFactory}. */
	EsFilePanelPlugin(ConnectionRegistry.TransportFactory transportFactory) {
		this.transportFactory = transportFactory;
	}

	// ------------------------------------------------------------------
	// Lifecycle
	// ------------------------------------------------------------------

	@Override
	public void preinit(NuclrPluginContext context) {
		Messages.use(context.getLocale());
		this.context = context;
		this.profileStore = new ConnectionProfileStore(context.getSettings());
		this.credentialStore = new CredentialStore(context.getCredentialStore());
		this.connectionRegistry = transportFactory == null ? new ConnectionRegistry()
				: new ConnectionRegistry(transportFactory);
		this.actions = new EsActions(profileStore, this::actionClient, connectionRegistry::disconnect);
		this.transfer = new EsTransfer(profileStore, credentialStore);
		this.currentResource = EsResource.explorerRoot();
		log.info("Elasticsearch Explorer panel plugin loaded");
	}

	@Override
	public void init() {
	}

	@Override
	public void unload() {
		connectionRegistry.disconnectAll();
		log.info("Elasticsearch Explorer panel plugin unloaded");
	}

	@Override
	public NuclrPluginContext getContext() {
		return context;
	}

	@Override
	public String uuid() {
		return uuid;
	}

	@Override
	public boolean onFocusGained() {
		focused = true;
		return true;
	}

	@Override
	public void onFocusLost() {
		focused = false;
	}

	@Override
	public boolean isFocused() {
		return focused;
	}

	@Override
	public void closeResource() {
		// Every listing is fetched whole in openResource; nothing stays open per resource.
	}

	@Override
	public NuclrResource getCurrentResource() {
		return currentResource;
	}

	@Override
	public boolean supports(NuclrResource resource) {
		return resource instanceof EsResource;
	}

	// ------------------------------------------------------------------
	// Alt+F1 / Alt+F2 drive picker
	// ------------------------------------------------------------------

	@Override
	public MenuItemsHolder getPluginMenuItems() {
		var item = new MenuItem();
		item.setText("Elasticsearch Explorer");
		item.setPath(EsResource.explorerRoot());
		item.setUuid(PluginIds.PLUGIN_ID + ":explorer");

		var holder = new MenuItemsHolder();
		holder.setTitle("Elasticsearch");
		holder.setMenuItems(List.of(item));
		return holder;
	}

	// ------------------------------------------------------------------
	// Listing
	// ------------------------------------------------------------------

	@Override
	public NuclrResourceData openResource(NuclrResource resourceToOpen, AtomicBoolean cancelled) {
		return openResource(resourceToOpen, cancelled, null);
	}

	@Override
	public NuclrResourceData openResource(NuclrResource resourceToOpen, AtomicBoolean cancelled, EntrySink sink) {
		if (!(resourceToOpen instanceof EsResource es)) {
			return null;
		}
		try {
			return switch (es.getKind()) {
				case EXPLORER_ROOT -> listConnections(sink);
				case CONNECTION -> listIndices(es, sink);
				case INDEX -> listIndexFolder(es, cancelled, sink);
				case DOCS -> listDocs(es, sink);
				case FILE, DOC, LIMIT_MARKER -> null;
			};
		} catch (ConnectCancelled cancelledByUser) {
			return new NuclrResourceData();
		} catch (Exception e) {
			log.error("Failed to open Elasticsearch resource {}: {}", es.getFullPath(), e.getMessage(), e);
			if (e instanceof EsHttpException http && http.isUnauthorized() && es.getProfileId() != null) {
				// A rejected secret should be asked for again next time, not reused forever.
				connectionRegistry.disconnect(es.getProfileId());
			}
			showErrorDialog(tr("panel.title"), tr("error.open", es.getName(), e.getMessage()));
			return new NuclrResourceData();
		}
	}

	private static NuclrResourceData listing(List<String> columns, EntrySink sink) {
		var data = new NuclrResourceData();
		data.getColumnNames().addAll(columns);
		if (sink != null) {
			sink.columns(columns);
		}
		return data;
	}

	private static void add(NuclrResourceData data, EntrySink sink, NuclrResource entry) {
		data.getEntries().add(entry);
		if (sink != null) {
			sink.add(entry);
		}
	}

	private NuclrResourceData listConnections(EntrySink sink) {
		currentResource = EsResource.explorerRoot();
		var data = listing(List.of("Name", "Status", "URL"), sink);
		for (EsConnectionProfile profile : profileStore.loadAll()) {
			var entry = EsResource.connection(profile);
			entry.getMetadata().put("Status", connectionRegistry.isConnected(profile.getId()) ? tr("status.connected") : "");
			add(data, sink, entry);
		}
		return data;
	}

	private NuclrResourceData listIndices(EsResource connectionRes, EntrySink sink) throws Exception {
		currentResource = connectionRes;
		String profileId = connectionRes.getProfileId();
		if (profileStore.findById(profileId) == null) {
			return new NuclrResourceData();
		}
		EsClient client = ensureConnected(profileId);
		var data = listing(List.of("Name", "Type", "Health", "Docs", "Size", "Aliases"), sink);
		add(data, sink, EsResource.parentEntry(EsResource.explorerRoot()));
		for (IndexEntry entry : client.indices()) {
			String type = entry.kind() == IndexKind.DATA_STREAM ? tr("type.data.stream") : tr("type.index");
			add(data, sink, EsResource.index(profileId, entry, type));
		}
		return data;
	}

	private NuclrResourceData listIndexFolder(EsResource indexRes, AtomicBoolean cancelled, EntrySink sink)
			throws Exception {
		currentResource = indexRes;
		String profileId = indexRes.getProfileId();
		EsClient client = ensureConnected(profileId);
		IndexEntry entry = indexRes.getIndexEntry() != null ? indexRes.getIndexEntry()
				: findIndex(client, indexRes.getIndexName());

		var data = listing(List.of("Name", "Size"), sink);
		EsConnectionProfile profile = profileStore.findById(profileId);
		if (profile != null) {
			add(data, sink, EsResource.parentEntry(EsResource.connection(profile)));
		}
		add(data, sink, EsResource.docs(profileId, indexRes.getIndexName()));

		IndexFiles.Result built = IndexFiles.build(client, entry, cancelled);
		String timeField = MappingFields.timeField(built.fields());
		if (timeField != null) {
			timeFieldByIndex.put(indexRes.getUuid(), timeField);
		} else {
			timeFieldByIndex.remove(indexRes.getUuid());
		}
		for (IndexFiles.VirtualFile file : built.files()) {
			add(data, sink, EsResource.file(profileId, indexRes.getIndexName(), file.name(), file.content()));
		}
		return data;
	}

	/** The listing entry for {@code name}, or a bare index when the cluster no longer lists it. */
	private static IndexEntry findIndex(EsClient client, String name) throws Exception {
		for (IndexEntry e : client.indices()) {
			if (e.name().equals(name)) {
				return e;
			}
		}
		return new IndexEntry(name, IndexKind.INDEX, "", "", 0, 0, List.of(), List.of(), null);
	}

	private NuclrResourceData listDocs(EsResource docsRes, EntrySink sink) throws Exception {
		currentResource = docsRes;
		String profileId = docsRes.getProfileId();
		String indexName = docsRes.getIndexName();
		EsClient client = ensureConnected(profileId);

		EsResource indexRes = EsResource.index(profileId, indexName, (IndexEntry) null);
		String timeField = timeFieldByIndex.get(indexRes.getUuid());
		if (timeField == null) {
			// Opened without passing through the index folder (a refresh after a restart):
			// learn the time field from the mapping. A data stream answers with one mapping
			// per backing index; they share the time field, so any of them will do.
			JsonNode mapping = client.jsonOrNull("/" + EsClient.encode(indexName) + "/_mapping");
			if (mapping != null && mapping.size() > 0) {
				timeField = MappingFields.timeField(
						MappingFields.flatten(mapping.properties().iterator().next().getValue().path("mappings")));
			}
		}

		var data = listing(List.of("Name", "Timestamp", "Size", "Index"), sink);
		add(data, sink, EsResource.parentEntry(indexRes));

		EsClient.SearchPage page = client.latestDocuments(indexName, timeField, DOC_CAP);
		var writer = client.mapper().writerWithDefaultPrettyPrinter();
		// Compared ignoring case: copied out, a.json and A.json would land on one file.
		var names = new HashSet<String>();
		for (EsClient.Hit hit : page.hits()) {
			String json = writer.writeValueAsString(hit.source()) + "\n";
			String fileName = EsResource.docFileName(hit.id());
			if (!names.add(fileName.toLowerCase(Locale.ROOT))) {
				fileName = EsResource.docFileName(hit.index(), hit.id());
				names.add(fileName.toLowerCase(Locale.ROOT));
			}
			add(data, sink, EsResource.doc(profileId, indexName, hit.index(), hit.id(), json,
					timeField == null ? null : valueAt(hit.source(), timeField), fileName));
		}
		if (page.total() > page.hits().size()) {
			String total = NumberFormat.getIntegerInstance(Messages.locale()).format(page.total())
					+ (page.totalIsLowerBound() ? "+" : "");
			String shown = String.valueOf(page.hits().size());
			add(data, sink, EsResource.limitMarker(profileId, indexName, timeField != null
					? tr("docs.limit.newest", shown, total, timeField)
					: tr("docs.limit.first", shown, total)));
		}
		return data;
	}

	/** {@code a.b.c} looked up as nested objects first, then as a literal dotted key. */
	static String valueAt(JsonNode source, String dottedPath) {
		JsonNode literal = source.path(dottedPath);
		if (!literal.isMissingNode()) {
			return literal.asString("");
		}
		JsonNode node = source;
		for (String part : dottedPath.split("\\.")) {
			node = node.path(part);
		}
		return node.isMissingNode() || node.isNull() ? "" : node.asString("");
	}

	/**
	 * The client for {@code profileId}, connecting on first use. Only a connection whose
	 * auth type needs a secret is ever asked for one.
	 */
	private EsClient ensureConnected(String profileId) throws Exception {
		EsClient existing = connectionRegistry.get(profileId);
		if (existing != null) {
			return existing;
		}
		// One first use at a time per connection: a second caller waits here and then
		// finds the client, rather than asking for the secret again or connecting twice.
		synchronized (connectionRegistry.lockFor(profileId)) {
			return connectOnce(profileId);
		}
	}

	private EsClient connectOnce(String profileId) throws Exception {
		EsClient existing = connectionRegistry.get(profileId);
		if (existing != null) {
			return existing;
		}
		EsConnectionProfile profile = profileStore.findById(profileId);
		if (profile == null) {
			throw new IllegalStateException("Unknown connection: " + profileId);
		}
		String secret = profile.needsSecret() ? credentialStore.loadPassword(profileId) : null;
		boolean remember = false;
		if (secret == null && profile.needsSecret()) {
			SecretPrompt prompt = promptForSecret(tr("secret.prompt", profile.getName()));
			if (prompt == null) {
				throw new ConnectCancelled();
			}
			secret = prompt.secret();
			remember = prompt.remember();
		}
		EsClient client = connectionRegistry.connect(profile, secret);
		if (remember && secret != null) {
			warnIfNotStored(credentialStore.savePassword(profileId, secret.toCharArray()));
		}
		return client;
	}

	/**
	 * {@link #ensureConnected} for an action: the same stored secret or prompt, with a
	 * dismissed prompt reported as {@code null} rather than an exception.
	 */
	private EsClient actionClient(EsConnectionProfile profile) throws Exception {
		try {
			return ensureConnected(profile.getId());
		} catch (ConnectCancelled e) {
			return null;
		}
	}

	// ------------------------------------------------------------------
	// Location / selection text
	// ------------------------------------------------------------------

	@Override
	public String getCurrentLocationDisplayText() {
		EsResource r = currentResource;
		if (r == null || r.getKind() == ResourceKind.EXPLORER_ROOT) {
			return tr("panel.title");
		}
		String connection = connectionDisplayName(r.getProfileId());
		return switch (r.getKind()) {
			case CONNECTION -> connection;
			case INDEX -> connection + " / " + r.getIndexName();
			case DOCS -> connection + " / " + r.getIndexName() + " / docs";
			default -> r.getFullPath();
		};
	}

	@Override
	public String getSelectionSummaryText(List<NuclrResource> selectedResources) {
		if (selectedResources == null || selectedResources.isEmpty()) {
			return "";
		}
		return selectedResources.size() == 1
				? tr("summary.items.one")
				: tr("summary.items.many", String.valueOf(selectedResources.size()));
	}

	private String connectionDisplayName(String profileId) {
		EsConnectionProfile profile = profileStore.findById(profileId);
		return profile != null ? profile.getName() : String.valueOf(profileId);
	}

	// ------------------------------------------------------------------
	// Menus (F-key bar + right-click) and actions
	// ------------------------------------------------------------------

	/** The resource under the cursor, or where the panel stands when there is none (an empty root). */
	private EsResource menuTarget(NuclrResource resource) {
		return resource instanceof EsResource es ? es : currentResource;
	}

	private static boolean isConnectionFocused(NuclrResource resource) {
		return resource instanceof EsResource es && es.getKind() == ResourceKind.CONNECTION;
	}

	private static NuclrMenuResource sort(String label, String functionKey, String criterion, String columnLabel) {
		return new NuclrMenuResource(label, functionKey,
				SortEventPrefix + criterion + (columnLabel == null ? "" : ":" + columnLabel));
	}

	private void addSortItems(List<NuclrMenuResource> items) {
		EsResource here = currentResource;
		if (here == null) {
			return;
		}
		items.add(sort(tr("sort.name"), "Ctrl+F3", "name", "Name"));
		if (here.getKind() != ResourceKind.EXPLORER_ROOT) {
			items.add(sort(tr("sort.size"), "Ctrl+F6", "size", "Size"));
		}
		// Unsorted is the order the cluster returned: newest first inside docs/.
		items.add(sort(tr("sort.unsort"), "Ctrl+F7", "unsorted", null));
		items.add(sort(tr("sort.dialog"), "Ctrl+F12", "dialog", null));
	}

	@Override
	public List<NuclrMenuResource> menuItems(NuclrResource resource) {
		var items = new ArrayList<NuclrMenuResource>();
		addSortItems(items);
		EsResource target = menuTarget(resource);
		if (target == null) {
			return items;
		}
		switch (target.getKind()) {
			case EXPLORER_ROOT, CONNECTION -> {
				items.add(new NuclrMenuResource(tr("menu.new.connection"), "F7", ActionNewConnection));
				if (isConnectionFocused(resource)) {
					items.add(new NuclrMenuResource(tr("menu.edit.connection"), "F4", ActionEditConnection));
					items.add(new NuclrMenuResource(tr("menu.delete.connection"), "F8", ActionDeleteConnection));
				}
			}
			case FILE, DOC -> items.add(new NuclrMenuResource(tr("menu.copy"), "F5", ActionCopy));
			default -> {
				// Indices and docs/ folders are read-only; nothing to offer on the bar.
			}
		}
		return items;
	}

	@Override
	public List<NuclrContextMenuItem> contextMenuItems(NuclrResource focusedResource, List<NuclrResource> selectedResources) {
		EsResource target = menuTarget(focusedResource);
		if (target == null) {
			return List.of();
		}
		var newConnection = NuclrContextMenuItem.builder().label(tr("context.new.connection")).actionType(ActionNewConnection).build();
		return switch (target.getKind()) {
			case EXPLORER_ROOT -> List.of(newConnection);
			case CONNECTION -> {
				if (!isConnectionFocused(focusedResource)) {
					yield List.of(newConnection);
				}
				String profileId = ((EsResource) focusedResource).getProfileId();
				yield List.of(
						newConnection,
						NuclrContextMenuItem.builder().label(tr("context.edit.connection")).actionType(ActionEditConnection).build(),
						NuclrContextMenuItem.builder().label(tr("context.delete.connection")).actionType(ActionDeleteConnection)
								.destructive(true).build(),
						NuclrContextMenuItem.separator(),
						NuclrContextMenuItem.builder().label(tr("context.disconnect")).actionType(ActionDisconnect)
								.enabled(connectionRegistry.isConnected(profileId)).build());
			}
			default -> List.of();
		};
	}

	@Override
	public void act(BaseNuclrPlugin other, String actionType, List<NuclrResource> selectedResources,
			NuclrResource focusedResource, Map<String, Object> data, NuclrPluginCallback callback) {

		// Configs > Export / Import in Commander: saved connections in and out.
		if (EsTransfer.handles(actionType)) {
			transfer.handle(actionType, data);
			return;
		}

		// Actions declared in actions.json (agents, command palette). They need no pane,
		// selection or open resource, so they run the same on the headless instance the
		// commander keeps for them.
		if (EsActions.handles(actionType)) {
			actions.run(actionType, data, callback);
			return;
		}

		switch (actionType) {
			case ActionNewConnection -> handleNewConnection(data);
			case ActionEditConnection -> handleEditConnection(focusedResource, data);
			case ActionDeleteConnection -> handleDeleteConnection(focusedResource, selectedResources, data);
			case ActionDisconnect -> handleDisconnect(focusedResource, data);
			case ActionCopy -> handleCopy(other, selectedResources, focusedResource, data, callback);
			default -> {
				// Cluster content is read-only: nothing else is offered, so nothing else should arrive.
			}
		}
	}

	private void handleCopy(BaseNuclrPlugin other, List<NuclrResource> selectedResources, NuclrResource focusedResource,
			Map<String, Object> data, NuclrPluginCallback callback) {
		if (other == null || other.uuid().equals(this.uuid) || other instanceof QuickViewNuclrPlugin) {
			return; // no in-place copy target for a read-only virtual panel
		}
		other.act(null, ActionAcceptCopy, selectedResources, focusedResource, data, callback);
	}

	/** Test Connection in the editor: a {@code GET /} through a client nobody keeps. */
	private String testConnection(EsConnectionProfile profile, String typedSecret) throws Exception {
		String secret = typedSecret;
		if (secret == null && profile.needsSecret() && profile.getId() != null) {
			secret = credentialStore.loadPassword(profile.getId());
		}
		try (EsClient client = connectionRegistry.open(profile, secret)) {
			EsClient.ClusterInfo info = client.info();
			return tr("editor.test.ok", info.product(), info.clusterName());
		}
	}

	private void handleNewConnection(Map<String, Object> data) {
		ConnectionEditorDialog.Result result = ConnectionEditorDialog.showNew(activeWindow(), this::testConnection);
		if (result == null) {
			return;
		}
		EsConnectionProfile profile = profileStore.add(result.profile());
		if (result.rememberSecret() && result.secret() != null) {
			warnIfNotStored(credentialStore.savePassword(profile.getId(), result.secret().toCharArray()));
		}
		putRefresh(data);
	}

	private void handleEditConnection(NuclrResource focusedResource, Map<String, Object> data) {
		String profileId = connectionIdOf(focusedResource);
		EsConnectionProfile existing = profileId == null ? null : profileStore.findById(profileId);
		if (existing == null) {
			return;
		}
		ConnectionEditorDialog.Result result = ConnectionEditorDialog.showEdit(activeWindow(), existing,
				credentialStore.hasPassword(profileId), this::testConnection);
		if (result == null) {
			return;
		}
		connectionRegistry.disconnect(profileId); // the URL or secret may have changed
		profileStore.update(result.profile());
		if (!result.rememberSecret()) {
			credentialStore.deletePassword(profileId);
		} else if (result.secret() != null) {
			warnIfNotStored(credentialStore.savePassword(profileId, result.secret().toCharArray()));
		}
		putRefresh(data);
	}

	private void handleDeleteConnection(NuclrResource focusedResource, List<NuclrResource> selectedResources,
			Map<String, Object> data) {
		var ids = new LinkedHashSet<String>();
		List<NuclrResource> targets = selectedResources != null && !selectedResources.isEmpty()
				? selectedResources
				: focusedResource != null ? List.of(focusedResource) : List.of();
		for (NuclrResource r : targets) {
			if (r instanceof EsResource es && es.getKind() == ResourceKind.CONNECTION) {
				ids.add(es.getProfileId());
			}
		}
		if (ids.isEmpty()) {
			return;
		}
		int choice = JOptionPane.showConfirmDialog(activeWindow(),
				ids.size() == 1 ? tr("delete.confirm.one") : tr("delete.confirm.many", String.valueOf(ids.size())),
				tr("delete.title"), JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
		if (choice != JOptionPane.YES_OPTION) {
			return;
		}
		deleteConnections(ids);
		putRefresh(data);
	}

	/** Forget the connections: client, profile and stored secret. Separate from the dialog for tests. */
	void deleteConnections(Iterable<String> ids) {
		for (String id : ids) {
			connectionRegistry.disconnect(id);
			profileStore.delete(id);
			credentialStore.deletePassword(id);
		}
	}

	private void handleDisconnect(NuclrResource focusedResource, Map<String, Object> data) {
		String id = connectionIdOf(focusedResource);
		if (id != null) {
			connectionRegistry.disconnect(id);
			putRefresh(data);
		}
	}

	private static String connectionIdOf(NuclrResource resource) {
		return resource instanceof EsResource es ? es.getProfileId() : null;
	}

	private static void putRefresh(Map<String, Object> data) {
		if (data == null) {
			return;
		}
		try {
			data.put("result.refresh", Boolean.TRUE);
		} catch (UnsupportedOperationException ignored) {
			// an immutable payload map; nothing more we can do to request a refresh
		}
	}

	// ------------------------------------------------------------------
	// Small Swing helpers
	// ------------------------------------------------------------------

	/** @return the entered secret (blank becomes {@code null}), or {@code null} if cancelled. */
	private SecretPrompt promptForSecret(String prompt) {
		if (GraphicsEnvironment.isHeadless()) {
			log.warn("Cannot ask without a display: {}", prompt);
			return null;
		}
		Supplier<SecretPrompt> ask = () -> {
			var field = new JPasswordField(24);
			var rememberBox = new JCheckBox(tr("secret.remember"), true);
			var panel = new JPanel(new BorderLayout(6, 6));
			panel.add(new JLabel(prompt), BorderLayout.NORTH);
			panel.add(field, BorderLayout.CENTER);
			panel.add(rememberBox, BorderLayout.SOUTH);
			int choice = JOptionPane.showConfirmDialog(activeWindow(), panel, tr("secret.title"),
					JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
			if (choice != JOptionPane.OK_OPTION) {
				return null;
			}
			String typed = new String(field.getPassword());
			return new SecretPrompt(typed.isBlank() ? null : typed, rememberBox.isSelected());
		};
		if (SwingUtilities.isEventDispatchThread()) {
			return ask.get();
		}
		var result = new AtomicReference<SecretPrompt>();
		try {
			SwingUtilities.invokeAndWait(() -> result.set(ask.get()));
		} catch (Exception e) {
			return null;
		}
		return result.get();
	}

	private void warnIfNotStored(String failureReason) {
		if (failureReason != null) {
			showErrorDialog(tr("secret.not.stored.title"), tr("secret.not.stored", failureReason));
		}
	}

	private void showErrorDialog(String title, String message) {
		if (GraphicsEnvironment.isHeadless()) {
			log.warn("{}: {}", title, message);
			return;
		}
		Runnable show = () -> JOptionPane.showMessageDialog(activeWindow(), message, title, JOptionPane.ERROR_MESSAGE);
		if (SwingUtilities.isEventDispatchThread()) {
			show.run();
		} else {
			SwingUtilities.invokeLater(show);
		}
	}

	private static Window activeWindow() {
		return KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
	}
}
