# es.indices.list - List indices and data streams

Lists what a connection holds: plain indices and data streams, with health,
document count, store size and aliases.

- Hidden and system indices (`.kibana`, `.security`, ...) are left out, and so
  are the backing indices of a data stream: use the data stream's name instead.
  The other `es.*` actions still accept a hidden index named in full.
- `nameLike` takes `*` wildcards and ignores case: `logs-*` finds `logs-app-default`.
- `sizeBytes` counts replicas too. `docs` counts top-level documents as the
  cluster reports them; for an exact figure with a filter use `es.count`.
- At most `limit` entries come back (500 by default); `truncated` says when there
  were more. Narrow with `nameLike`.

Example: `{ "connection": "prod-logs", "nameLike": "orders*" }`
