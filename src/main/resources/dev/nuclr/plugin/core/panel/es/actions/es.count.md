# es.count - Count documents

Counts documents exactly, all of them or those matching a query.

- `index` takes an index, alias, data stream, pattern (`logs-*`) or a
  comma-separated list.
- `query` is the value of `"query"` in the query DSL, not the whole body:
  `{ "range": { "@timestamp": { "gte": "now-1h" } } }`.
- Cheaper than a search and never capped at 10,000, so prefer it when only the
  number matters.

Example: `{ "connection": "prod-logs", "index": "orders", "query": { "term": { "status": "failed" } } }`
