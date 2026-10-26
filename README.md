# 🔎 Nuclr Elasticsearch Explorer

Browse an Elasticsearch or OpenSearch cluster in [Nuclr Commander](https://nuclr.dev)
as if it were a filesystem. Indices and data streams are folders; their mapping,
settings and newest documents are files, so the navigation, quick view and copy
keys you already use on files work on your cluster too.

**Read-only by design.** Every request passes an allow-list before it leaves the
machine: `GET`, plus `POST` to `_search`, `_count`, `_field_caps` and `_msearch`
only. Anything that could change the cluster is refused, whatever the
credentials allow. A read-only API key is still a good second lock.

```text
Elasticsearch Explorer
└── Prod logs (a saved connection)
    ├── orders                   (an index)
    │   ├── docs/                (the newest 500 documents, as <id>.json)
    │   ├── _mapping.json
    │   ├── _fields.csv
    │   ├── _settings.json
    │   ├── _settings_defaults.json
    │   └── _aliases.json
    └── logs-app-default         (a data stream)
        ├── docs/
        ├── ...
        └── _index_template.json
```

## ✨ What's in an index folder

| File | What it holds |
|---|---|
| `docs/` | The newest 500 documents, newest first by `@timestamp` (or the first date field). A last row says how many there are in all |
| `_mapping.json` | The mapping, without the `{"index": {"mappings": ...}}` wrapper |
| `_fields.csv` | One row per field: path, type, analyzer, index, doc_values. Multi-fields like `title.keyword` and runtime fields included. Opens as a sortable table |
| `_settings.json` | The index settings, minus what the cluster maintains itself (uuid, creation date, version, provided name), so two indices compare cleanly |
| `_settings_defaults.json` | Every default the index runs with (`include_defaults=true`): the answer to "what is the refresh interval, really?" |
| `_aliases.json` | Aliases pointing at the index |
| `_index_template.json` | Data streams only: the template that actually controls the mapping |

For a data stream, mapping and settings come from its write index (the newest
backing index). Backing indices themselves are not listed, nor are hidden and
system indices such as `.kibana` and `.security`.

A file the cluster cannot produce (an endpoint an older version lacks, say) is
left out rather than failing the folder.

## 🚀 Getting started

1. Press `Alt+F1` / `Alt+F2` and choose **Elasticsearch → Elasticsearch Explorer**.
   On Linux, `Ctrl+Shift+1` / `Ctrl+Shift+2`.
2. Press `F7` for a new connection.

| Field | What it is |
|---|---|
| **URL or Cloud ID** | `https://host:9200`, or the Cloud ID from the Elastic Cloud console |
| **Authentication** | None, username and password, API key (encoded, or `id:key`), or bearer token |
| **CA certificate** | A PEM file for a self-signed cluster, e.g. Elasticsearch 8's `http_ca.crt` |
| **Trust any certificate** | For throwaway local clusters only |

**Test Connection** tries it without saving anything.

## ⌨️ Keys

| Key | Where | Does |
|---|---|---|
| `F7` | Explorer root, connections | New connection |
| `F4` / `F8` | On a connection | Edit / delete connection (the profile, not the cluster) |
| `F3` / `Ctrl+Q` | On a file or document | View / quick view |
| `F5` | On a file or document | Copy to the other panel |
| `Ctrl+F3` / `Ctrl+F6` / `Ctrl+F7` | Anywhere | Sort by name / size / back to the cluster's order |

## 🤖 For AI agents

Agents in your AI projects can use your saved connections through five read-only
tools. They never see a password, API key or token: if one is needed and not
stored, you are asked in Commander.

| Tool | Does |
|---|---|
| `es_connections_list` | The saved connections: id, name, URL, auth type |
| `es_indices_list` | Indices and data streams with health, docs, size and aliases |
| `es_mapping` | The fields of an index, alias, data stream or pattern as a flat list, with type conflicts between indices flagged |
| `es_count` | An exact document count, with an optional query |
| `es_search` | A search: query, sort, chosen fields, paging and aggregations, capped in size |

The same allow-list applies, so an agent can look but never change anything.

## 🔐 Credentials

Passwords, API keys and tokens go to the OS credential store (Windows Credential
Manager, macOS Keychain, Linux Secret Service), keyed by connection. They are
never written to the profile and never logged. A rejected secret is asked for
again on the next open.

## 🏗️ Building

Needs Maven 3.9+ and JDK 25.

```bash
mvn clean package    # compile, test, package
mvn clean verify     # ...and sign
```

The suite runs headless against canned cluster responses, so it needs no
Elasticsearch server. The bundle ships no client library: the plugin speaks
plain REST, which works the same on Elasticsearch 7, 8 and 9 and OpenSearch.

## 📄 License

Apache License 2.0, see [LICENSE](LICENSE).
