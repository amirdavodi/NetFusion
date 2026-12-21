# NetFusion

An Android app that installs a private Cloudflare Worker on **your own** Cloudflare account, automatically, with your
own API token. Nothing is shared: no common server, no public proxy.

Status: milestone 1 (installer). See `docs/WORKER-MODE.md` for the design and the known limits.
The earlier bonding / server version is kept in the git tag `netfusion-bonding-final`.

Tests: `node ci/worker-test.mjs`, `node ci/worker-e2e.mjs` (needs Node 22), `gradle :app:testDebugUnitTest`.
