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
package dev.nuclr.plugin.core.panel.es.connection;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.nuclr.plugin.core.panel.es.client.EsClient;
import dev.nuclr.plugin.core.panel.es.client.EsTransport;
import dev.nuclr.plugin.core.panel.es.client.HttpEsTransport;

/**
 * One {@link EsClient} per connection, kept while the plugin is loaded so the secret is
 * asked for (or read from the keychain) once rather than on every folder.
 */
public final class ConnectionRegistry {

	/** Makes the transport for a connection; a seam so tests can answer with canned JSON. */
	@FunctionalInterface
	public interface TransportFactory {
		EsTransport open(EsConnectionProfile profile, String secret) throws IOException;
	}

	private final Map<String, EsClient> clients = new ConcurrentHashMap<>();
	private final Map<String, Object> locks = new ConcurrentHashMap<>();
	private final TransportFactory factory;

	public ConnectionRegistry() {
		this(HttpEsTransport::new);
	}

	public ConnectionRegistry(TransportFactory factory) {
		this.factory = factory;
	}

	public EsClient get(String profileId) {
		return clients.get(profileId);
	}

	public boolean isConnected(String profileId) {
		return clients.containsKey(profileId);
	}

	/**
	 * The lock first use of a connection holds, from looking for a client through
	 * asking for the secret to connecting, so two callers at once (two actions, an action
	 * and a pane) share one client instead of each making one and closing the other's.
	 */
	public Object lockFor(String profileId) {
		return locks.computeIfAbsent(profileId, id -> new Object());
	}

	/**
	 * The kept client for {@code profile}, or a new one checked with a {@code GET /} so a
	 * bad URL or secret fails here. A client already kept is returned as it is: closing
	 * it could pull it from under a caller that is using it.
	 */
	public EsClient connect(EsConnectionProfile profile, String secret) throws IOException {
		synchronized (lockFor(profile.getId())) {
			EsClient existing = clients.get(profile.getId());
			if (existing != null) {
				return existing;
			}
			EsClient client = open(profile, secret);
			try {
				client.info();
			} catch (IOException e) {
				client.close();
				throw e;
			}
			clients.put(profile.getId(), client);
			return client;
		}
	}

	/** A client not kept anywhere, for the editor's Test Connection. The caller closes it. */
	public EsClient open(EsConnectionProfile profile, String secret) throws IOException {
		return new EsClient(factory.open(profile, secret));
	}

	public void disconnect(String profileId) {
		EsClient client = clients.remove(profileId);
		if (client != null) {
			client.close();
		}
	}

	public void disconnectAll() {
		clients.keySet().forEach(this::disconnect);
	}
}
