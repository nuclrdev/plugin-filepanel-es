# es.search - Search documents

Runs a search and returns the matching documents and any aggregations. It is
read-only: the plugin builds the request itself and the cluster is only ever
asked to search.

- `index` takes an index, alias, data stream, pattern (`logs-*`) or a
  comma-separated list. Check field names and types with `es.mapping` first.
- `query` is the value of `"query"` in the query DSL. `match` for `text` fields,
  `term` / `terms` for `keyword`, numbers and booleans, `range` for dates and
  numbers, `bool` to combine. Omitted, every document matches.
- `sort` is as in the search API: `[{ "@timestamp": "desc" }]`. Sort and
  aggregate on `keyword`, numeric or date fields, not on `text`.
- `fields` limits each hit's `source` to these fields (wildcards allowed). Use it
  on wide documents: results are capped at about a million characters, and
  `truncated: true` says hits were dropped to stay under it. A single hit too
  large on its own comes back without its source, with `sourceLeftOut` saying
  how large it was.
- `size` is 20 by default, 1000 at most; `size: 0` with `aggs` returns only the
  aggregations. For "how many", use `es.count`.
- Paging: `from` works up to 10,000 hits. For deeper pages pass the last hit's
  `sort` values as `searchAfter`, with the same `sort` (add a unique tie-breaker
  field so pages do not overlap).
- `total` stops at 10,000 unless `exactTotal: true`; `totalIsLowerBound` says
  when it did.
- `aggs` is as in the search API. Aggregation results over about 200,000
  characters are replaced by a note; ask for fewer buckets.

Example: `{ "connection": "prod-logs", "index": "logs-*", "query": { "bool": { "filter": [ { "term": { "log.level": "error" } }, { "range": { "@timestamp": { "gte": "now-15m" } } } ] } }, "sort": [ { "@timestamp": "desc" } ], "fields": ["@timestamp", "message", "service.name"], "size": 50 }`
