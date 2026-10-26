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

/** Where an {@link EsResource} sits in {@code Explorer -> Connection -> Index -> files / docs -> doc}. */
public enum ResourceKind {
	EXPLORER_ROOT,
	CONNECTION,
	/** A plain index or a data stream. */
	INDEX,
	/** The {@code docs/} folder inside an index. */
	DOCS,
	/** A virtual file such as {@code _mapping.json}. */
	FILE,
	/** One document, as {@code <id>.json}. */
	DOC,
	/** Non-selectable last row saying the docs listing was capped. */
	LIMIT_MARKER
}
