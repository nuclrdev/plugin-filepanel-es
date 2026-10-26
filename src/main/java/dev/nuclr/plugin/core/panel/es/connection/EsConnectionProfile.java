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

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A saved cluster connection's non-secret metadata, persisted as JSON by
 * {@link ConnectionProfileStore}. The password, API key or token is deliberately never
 * a field here (see {@link CredentialStore}).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EsConnectionProfile implements Serializable {

	private String id;

	private String name;

	/**
	 * Where the cluster answers: an {@code http(s)://host:port} URL, or an Elastic Cloud
	 * id ({@code name:base64}), which {@link CloudId} turns into the URL on connect.
	 */
	private String url;

	@Builder.Default
	private AuthType authType = AuthType.NONE;

	/** Only used by {@link AuthType#BASIC}. */
	private String username;

	/** A PEM file with the CA that signed the cluster's certificate, e.g. ES 8's {@code http_ca.crt}. */
	private String caCertPath;

	/** Accept any certificate and host name. For a throwaway local cluster only. */
	private boolean trustAllCertificates;

	/** The URL a request is actually sent to: {@link #url} with a cloud id decoded. */
	@JsonIgnore
	public String getEffectiveUrl() {
		String raw = url == null ? "" : url.trim();
		String decoded = CloudId.toUrl(raw);
		String base = decoded != null ? decoded : raw;
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		return base;
	}

	/** Shown in the explorer root's URL column. */
	@JsonIgnore
	public String getDisplayTarget() {
		return getEffectiveUrl();
	}

	/** Whether connecting should ask for a secret when none is stored. */
	@JsonIgnore
	public boolean needsSecret() {
		return authType != null && authType.needsSecret();
	}
}
