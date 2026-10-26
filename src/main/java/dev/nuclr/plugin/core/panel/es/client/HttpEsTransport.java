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
package dev.nuclr.plugin.core.panel.es.client;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

import dev.nuclr.plugin.core.panel.es.connection.AuthType;
import dev.nuclr.plugin.core.panel.es.connection.EsConnectionProfile;

/**
 * {@link EsTransport} over the JDK's {@link HttpClient}. Plain REST rather than the
 * official client library, so one code path serves Elasticsearch 7, 8 and 9 and
 * OpenSearch, and nothing version-specific ships in the bundle.
 */
public final class HttpEsTransport implements EsTransport {

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

	private final String baseUrl;
	private final String authorization;
	private final HttpClient client;

	/**
	 * @param secret the password, API key or token for {@code profile}'s auth type, or
	 *               {@code null} when it needs none
	 */
	public HttpEsTransport(EsConnectionProfile profile, String secret) throws IOException {
		this.baseUrl = profile.getEffectiveUrl();
		if (baseUrl.isBlank()) {
			throw new IOException("The connection has no URL.");
		}
		URI.create(baseUrl); // fail now on a malformed URL rather than on the first request
		this.authorization = authorizationHeader(profile.getAuthType(), profile.getUsername(), secret);
		var builder = HttpClient.newBuilder()
				.connectTimeout(CONNECT_TIMEOUT)
				.followRedirects(HttpClient.Redirect.NORMAL);
		try {
			SSLContext ssl = sslContext(profile);
			if (ssl != null) {
				builder.sslContext(ssl);
			}
		} catch (GeneralSecurityException e) {
			throw new IOException("Could not set up TLS: " + e.getMessage(), e);
		}
		this.client = builder.build();
	}

	@Override
	public String send(String method, String path, String jsonBody) throws IOException {
		ReadOnlyGuard.check(method, path);
		var request = HttpRequest.newBuilder(URI.create(baseUrl + path))
				.timeout(REQUEST_TIMEOUT)
				.header("Accept", "application/json");
		if (authorization != null) {
			request.header("Authorization", authorization);
		}
		if (jsonBody != null) {
			request.header("Content-Type", "application/json");
			request.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
		} else {
			request.method(method, HttpRequest.BodyPublishers.noBody());
		}
		HttpResponse<String> response;
		try {
			response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted", e);
		}
		int status = response.statusCode();
		if (status >= 400) {
			throw new EsHttpException(status, "HTTP " + status + " from " + path + ": " + ErrorText.reason(response.body()));
		}
		return response.body();
	}

	@Override
	public void close() {
		client.close();
	}

	static String authorizationHeader(AuthType type, String username, String secret) {
		if (type == null || secret == null || secret.isBlank()) {
			return null;
		}
		return switch (type) {
			case NONE -> null;
			case BASIC -> "Basic " + base64((username == null ? "" : username) + ":" + secret);
			// Kibana hands out the already-encoded form; "id:key" is the raw pair.
			case API_KEY -> "ApiKey " + (secret.contains(":") ? base64(secret.trim()) : secret.trim());
			case BEARER -> "Bearer " + secret.trim();
		};
	}

	private static String base64(String text) {
		return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
	}

	private static SSLContext sslContext(EsConnectionProfile profile) throws GeneralSecurityException, IOException {
		TrustManager[] trust;
		if (profile.isTrustAllCertificates()) {
			trust = new TrustManager[] { new TrustEverything() };
		} else if (profile.getCaCertPath() != null && !profile.getCaCertPath().isBlank()) {
			trust = caTrust(Path.of(profile.getCaCertPath().trim()));
		} else {
			return null;
		}
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(null, trust, null);
		return context;
	}

	/** The JVM's own roots plus every certificate in the PEM file. */
	private static TrustManager[] caTrust(Path pem) throws GeneralSecurityException, IOException {
		KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
		store.load(null, null);
		var defaults = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		defaults.init((KeyStore) null);
		int n = 0;
		for (TrustManager tm : defaults.getTrustManagers()) {
			if (tm instanceof javax.net.ssl.X509TrustManager x509) {
				for (X509Certificate root : x509.getAcceptedIssuers()) {
					store.setCertificateEntry("jvm-" + n++, root);
				}
			}
		}
		try (InputStream in = Files.newInputStream(pem)) {
			for (Certificate cert : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
				store.setCertificateEntry("ca-" + n++, cert);
			}
		}
		var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		factory.init(store);
		return factory.getTrustManagers();
	}

	/**
	 * Accepts every certificate. Extending {@link X509ExtendedTrustManager} matters: the
	 * host-name check happens inside the trust manager's engine/socket overloads, so a
	 * plain {@code X509TrustManager} would still reject a self-signed cert issued for
	 * another name.
	 */
	private static final class TrustEverything extends X509ExtendedTrustManager {

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType) {
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return new X509Certificate[0];
		}
	}
}
