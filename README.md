# Pavlov Web

Web features for [Pavlov](https://github.com/thomascothran/pavlov), the
behavioral programming library.

## Layout

| Path | Contents |
| --- | --- |
| `modules/pavlov-web` | The published library. See its [README](modules/pavlov-web/README.md). |
| `examples/web` | Example app: browser-only page, Game of Life, and a sign-up form. |
| `examples/data-grid` | Data grid over a database, in progress. See its [plan](examples/data-grid/PLAN.md). |
| `dev/dev.clj` | Development entry point. |

Check out [pavlov](https://github.com/thomascothran/pavlov) next to this
repository. Development and Squint builds read Pavlov core from
`../pavlov/modules/pavlov`; the published jar depends on the Clojars release.

## Development

```bash
npm ci
(cd examples/data-grid && npm ci)
devenv up
```

`devenv up` runs `clj -A:dev:test -X dev/go!`, and keeps the data grid's
browser code up to date as files change. It starts:

| Service | Address |
| --- | --- |
| Example app | <http://localhost:5080/browser-only>, `/game-of-life` and `/sign-up` |
| Data grid | <http://localhost:5081> and <http://localhost:5081/orders> |
| nREPL (with shadow-cljs and piggieback) | 9908 |
| shadow-cljs UI | <http://localhost:9640> |

The example server refuses WebSocket connections from pages on other websites.
To allow some, list their origins:

```bash
ALLOWED_ORIGINS=https://app.example.com,https://admin.example.com \
  clojure -M:dev -m pavlov-web-example.app
```

## Tests

```bash
clj -X:test                      # JVM
clojure -M:dev:test -m shadow.cljs.devtools.cli compile test \
  --config-merge '{:autorun false}' && node out/node-tests.js
(cd modules/pavlov-web && npm ci && npm run test:squint)
(cd examples/web && npm ci && npm run test:squint)
(cd examples/web && npm run test:browser)   # Chrome, both compilers
(cd examples/data-grid && npm ci && npm run test:browser)
```

The data grid is tested with DuckDB. To test it with PostgreSQL too, as CI does,
give a database where the tests can create schemas:

```bash
PG_TEST_URL='jdbc:postgresql://localhost:5432/postgres?user=postgres' clojure -X:test
```

The browser tests build the bundles and start servers on ports 5181 and 5182. Set `CHROME_BIN` if Chrome is not in a usual place.

## Release

`deploy` (inside the devenv shell) publishes
`tech.thomascothran/pavlov-web` to Clojars as `5.4.<commit count>`.

## License

Eclipse Public License. See [LICENSE](LICENSE).
