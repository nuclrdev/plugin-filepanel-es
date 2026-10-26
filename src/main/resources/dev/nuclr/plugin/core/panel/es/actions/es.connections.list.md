# es.connections.list - List saved Elasticsearch connections

Lists the Elasticsearch and OpenSearch connections the user has saved in
Commander's Elasticsearch panel. Call it first: every other `es.*` action names
its connection by the `id` or `name` returned here.

- Only saved connections can be used. To work with a new cluster, ask the user to
  add it in the Elasticsearch panel (F7 there).
- A connection is opened on first use. If it needs a password, API key or token
  that is not stored, **the user** is asked in Commander, never you. If they
  dismiss the prompt, the action fails and says so.
- Secrets are never returned.
- Every `es.*` action is read-only: the plugin refuses any request that could
  change the cluster, whatever the credentials allow.
