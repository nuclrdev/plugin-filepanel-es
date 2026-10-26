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

/** How a connection authenticates. The secret itself lives in {@link CredentialStore}. */
public enum AuthType {

	/** No Authorization header: a local dev cluster with security off. */
	NONE,

	/** Username plus password. */
	BASIC,

	/**
	 * An API key, either the encoded form Kibana shows or {@code id:key}; the latter is
	 * base64-encoded before it is sent.
	 */
	API_KEY,

	/** A bearer token, e.g. a service account token. */
	BEARER;

	/** Whether connecting needs a secret at all. */
	public boolean needsSecret() {
		return this != NONE;
	}
}
