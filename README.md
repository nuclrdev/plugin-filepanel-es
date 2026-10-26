# 🔎 Nuclr Elasticsearch Explorer

Browse an Elasticsearch or OpenSearch cluster in [Nuclr Commander](https://nuclr.dev)
as if it were a folder on your disk. Indices and data streams are folders. Their
mapping, settings and newest documents are files. The keys you already use on files,
for moving around, quick view and copy, work on your cluster too.

And the agents in your AI projects can use the same connections: list indices, read
a mapping, count and search documents, without ever seeing a password.

> 🛡️ **Read-only by design.** Every request passes an allow-list before it leaves
> your machine: `GET`, plus `POST` to `_search`, `_count`, `_field_caps` and
> `_msearch`, nothing else. Indexing, deleting, `_bulk`, `_update_by_query`,
> settings changes: all refused, whatever the credentials would allow. A read-only
> API key is still a good second lock.

```text
Elasticsearch Explorer
├── 🔌 Prod logs                    a saved connection
│   ├── 📁 orders                   an index
│   │   ├── 📂 docs/                the newest 500 documents, as <id>.json
│   │   ├── 📄 _mapping.json
│   │   ├── 📊 _fields.csv
│   │   ├── ⚙️ _settings.json
│   │   ├── ⚙️ _settings_defaults.json
│   │   └── 🏷️ _aliases.json
│   └── 🌊 logs-app-default         a data stream
│       ├── 📂 docs/
│       ├── ...
│       └── 🧩 _index_template.json
└── 🔌 Local dev
```

## ✨ Features

- 🔌 **Connect** by URL or Elastic Cloud ID, with no auth, username and password,
  API key or bearer token. Elasticsearch 7, 8 and 9 and OpenSearch.
- 📂 **Browse** indices and data streams with health, document count, size and
  aliases in the columns. Hidden and system indices (`.kibana`, `.security`) and the
  backing indices of data streams stay out of the way.
- 📄 **Read the index as files.** Mapping, a flat field list, settings, defaults,
  aliases and the data stream's template: viewable with `F3`, previewable with
  `Ctrl+Q`, copyable with `F5`.
- 🕒 **See the newest documents** first, sorted by `@timestamp` or the index's
  first date field, one JSON file each.
- 🤖 **Share it with agents** in your AI projects through five read-only tools.
- 🔐 **Secrets in the OS credential store**, never in a config file.
- 🔒 **Self-signed clusters** work with their CA certificate, such as Elasticsearch 8's
  `http_ca.crt`.

## 🚀 Getting started

### 1️⃣ Open the panel

Press `Alt+F1` (left pane) or `Alt+F2` (right pane) and choose
**Elasticsearch → Elasticsearch Explorer**.

> 🐧 On Linux the window manager claims `Alt+F1` and `Alt+F2` first, so
> `Ctrl+Shift+1` and `Ctrl+Shift+2` do the same.

### 2️⃣ Add a connection

Press `F7`, or right-click and choose **New Connection…**.

| Field | What it is |
|---|---|
| **Name** | What the connection is called in the panel, and what agents call it |
| **URL or Cloud ID** | `https://host:9200`, or the Cloud ID from the Elastic Cloud console |
| **Authentication** | None, username and password, API key (encoded, or `id:key`), or bearer token |
| **Remember** | Keep the password, key or token in the OS credential store |
| **CA certificate** | A PEM file for a cluster with a self-signed certificate |
| **Trust any certificate** | For throwaway local clusters only: skips every certificate check |

**Test Connection** tries it without saving anything. `Esc` closes the dialog.

### 3️⃣ Browse

`Enter` opens a connection, then an index, then `docs/`. `F3` views a file, `Ctrl+Q`
previews it, `F5` copies it to the other pane: say `_mapping.json` next to your
code, or a handful of documents into a test fixture folder.

## 📁 What's in an index folder

| File | What it holds |
|---|---|
| 📂 `docs/` | The newest 500 documents, newest first. A last row says how many there are in all |
| 📄 `_mapping.json` | The mapping, without the `{"index": {"mappings": ...}}` wrapper |
| 📊 `_fields.csv` | One row per field: path, type, analyzer, index, doc_values. Multi-fields like `title.keyword` and runtime fields included. Opens as a sortable table |
| ⚙️ `_settings.json` | The index settings, minus what the cluster keeps for itself (uuid, creation date, version, provided name), so two indices compare cleanly |
| ⚙️ `_settings_defaults.json` | Every default the index runs with: the answer to "what is the refresh interval, really?" |
| 🏷️ `_aliases.json` | The aliases pointing at the index |
| 🧩 `_index_template.json` | Data streams only: the template that really decides the mapping |

- 🌊 For a data stream, mapping and settings come from its write index, the newest
  backing index.
- 🕒 `docs/` sorts by `@timestamp`, else `timestamp`, else the first top-level date
  field. Without one, documents come in the cluster's own order.
- 🏷️ A document's file name is its id. An id no file name can hold (`a/b`, `CON`, a
  very long one) gets a short hash added, `a_b~1f3e9c2a.json`, so two documents
  never share a name.
- 🙈 A file the cluster cannot produce, such as an endpoint an older version lacks,
  is left out rather than failing the whole folder.

## 🤖 Using it from AI projects

Agents in your AI projects reach your clusters through Commander. Commander makes
every call on their behalf, with your saved connections, so an agent never sees a
password, API key or token. It only ever learns connection names.

### Set it up

1. 💾 **Save the connection** in the Elasticsearch panel (`F7`), with **Remember**
   ticked if it needs a secret. You can also manage connections from **Configs →
   Connections** in Commander, on the **Elasticsearch** tab, or from the
   **Connections…** button in a profile.
2. 🧑‍💻 **Turn on Commander's tools for the agent.** In the project's agent profile,
   open the **MCP servers** tab and set **Nuclr Commander tools** to any mode. Every
   Elasticsearch tool only reads, so even **Read only** runs them all, and none of
   them ever asks you for approval.
3. 💬 **Ask.** For now, only Claude Code agents get these tools.

That's it. The plugin needs no setup in ai-projects itself: Commander offers every
plugin's tools to agents on its own, and the Elasticsearch tab in Configs →
Connections appears the same way.

### 🧰 The tools

| Tool | What the agent gets |
|---|---|
| `es_connections_list` | Your saved connections: id, name, URL, auth type. Never a secret |
| `es_indices_list` | Indices and data streams with health, document count, size and aliases, filtered by a `logs-*` style pattern |
| `es_mapping` | The fields of an index, alias, data stream or pattern as one flat list: type, analyzer, whether it can be searched or sorted, and the time field. Fields mapped differently across indices are flagged as conflicts |
| `es_count` | An exact document count, of everything or of a query |
| `es_search` | A search: query, sort, chosen fields, paging (`from`, or `searchAfter` for deep pages) and aggregations |

Each tool comes with a guide the agent reads, with tips on writing queries:
`match` for text fields, `term` for keywords, sort only on keyword, numeric and date
fields.

### 💡 Things to ask

> "Which indices on Prod logs grew the most, and what's in them?"

> "Show me the error logs of the checkout service from the last 15 minutes, newest first."

> "How many orders failed yesterday, by payment provider?"

> "Do `logs-app-*` and `logs-web-*` map `user.id` the same way?"

> "Read the mapping of `orders` and write the TypeScript type for one document."

### 🛟 Guard rails

- 🛡️ **Read-only, twice over.** The tools build every request themselves, and the
  same allow-list as the panel checks each one before it is sent.
- 📏 **Bounded answers.** A search returns 20 hits by default and 1000 at most, about
  a million characters in all. `truncated` says when hits were left out. A single
  document too large on its own comes back without its body, with a note on its size.
- 🔑 **You hold the keys.** If a connection needs a secret that isn't stored,
  Commander asks *you*, never the agent. A rejected secret is asked for again on
  the next call.
- 📜 **Every call is logged** in Commander's agent-actions log.
- ✋ **Cancel stops a call** straight away.

## ⌨️ Keys

| Key | Where | Does |
|---|---|---|
| `F7` | Explorer root, connections | New connection |
| `F4` | On a connection | Edit the connection |
| `F8` | On a connection | Delete the saved connection (never anything on the cluster) |
| `F3` / `Ctrl+Q` | On a file or document | View / quick view |
| `F5` | On a file or document | Copy to the other pane |
| `Ctrl+F3` / `Ctrl+F6` / `Ctrl+F7` | Anywhere | Sort by name / by size / back to the cluster's order |

Right-click a connection for **New**, **Edit**, **Delete** and **Disconnect**.

## 🔐 Credentials

Passwords, API keys and tokens go to the OS credential store, keyed by connection:
Windows Credential Manager, macOS Keychain or the Linux Secret Service. They are
never written to the connection profile and never logged. Deleting a connection
forgets its secret too.

## 🏗️ Building

Needs Maven 3.9+ and JDK 25.

```bash
mvn clean package    # compile, test, package
mvn clean verify     # ...and sign
```

### 🧪 Tests

The suite runs headless against canned cluster responses, so it needs no
Elasticsearch server. It covers the read-only guard, Cloud IDs, the virtual files,
the panel and every agent tool, the way Commander calls them.

## 📦 What's in the bundle

| File | What it is |
|---|---|
| `filepanel-es-<version>.jar` | The plugin |
| `plugin.json` | The manifest Commander reads |

No client library ships with it: the plugin speaks the cluster's plain REST API,
which is the same on Elasticsearch 7, 8 and 9 and OpenSearch.

## 📄 License

Apache License 2.0, see [LICENSE](LICENSE).
