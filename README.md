# Pavlov Web

Web features for [Pavlov](https://github.com/thomascothran/pavlov), the
behavioral programming library.

## Layout

| Path | Contents |
| --- | --- |
| `modules/pavlov-web` | The published library. See its [README](modules/pavlov-web/README.md). |
| `examples/web` | Example app: browser-only page and Game of Life. |
| `dev/dev.clj` | Development entry point. |

Check out [pavlov](https://github.com/thomascothran/pavlov) next to this
repository. Development and Squint builds read Pavlov core from
`../pavlov/modules/pavlov`; the published jar depends on the Clojars release.

## Development

```bash
npm ci
devenv up
```

`devenv up` runs `clj -A:dev:test -X dev/go!`, which starts:

| Service | Address |
| --- | --- |
| Example app | <http://localhost:5080/browser-only> and `/game-of-life` |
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
(cd examples/web && npm ci && npm run test:squint && npm run test:browser:squint)
```

## Release

`deploy` (inside the devenv shell) publishes
`tech.thomascothran/pavlov-web` to Clojars as `5.4.<commit count>`.

## License

Eclipse Public License. See [LICENSE](LICENSE).
