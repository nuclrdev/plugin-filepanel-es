# es.mapping - Read an index mapping

Returns the fields of an index, alias, data stream or pattern as one flat list.
Call it before writing a query against an index you have not seen: it tells you
which fields exist, which are `text` (full-text, use `match`) and which are
`keyword` (exact, use `term`, sort and aggregate on them).

- `field` is the dotted path, ready for a query: `host.name`, and multi-fields
  such as `title.keyword` as rows of their own. Runtime fields are typed
  `keyword (runtime)` and so on.
- `indexed: false` means the field cannot be searched; `docValues: false` means
  it cannot be sorted or aggregated. Both are left out when true.
- An alias, data stream or pattern covers several indices. Their fields are
  merged: a type or analyzer that differs between them is shown as
  `"long | keyword"`, and `indexed: false` / `docValues: false` appear as soon as
  one index says so. Any field the indices map differently is listed in
  `conflicts`; queries on it may fail or miss documents on some indices.
- `timeField` is the field to sort by for "newest first": `@timestamp`, else
  `timestamp`, else the first top-level date field, counting only fields that
  are a sortable date in every index covered; `null` if there is none.
- `raw: true` adds the mapping JSON as the cluster stores it, from the newest
  index covered. It can be large; the flat list is usually enough.

Example: `{ "connection": "prod-logs", "index": "logs-app-default" }`
