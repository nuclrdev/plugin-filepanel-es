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

/** The cluster answered, with an error status. Carries the status so 404 can mean "absent". */
public final class EsHttpException extends IOException {

	private static final long serialVersionUID = 1L;

	private final int status;

	public EsHttpException(int status, String message) {
		super(message);
		this.status = status;
	}

	public int status() {
		return status;
	}

	public boolean isNotFound() {
		return status == 404;
	}

	public boolean isUnauthorized() {
		return status == 401 || status == 403;
	}
}
