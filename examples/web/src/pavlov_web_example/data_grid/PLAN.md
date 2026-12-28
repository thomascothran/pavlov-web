# Data Grid Plan

Status: proposed. No code yet.

## Goal

A grid over any table, view or query that next.jdbc can read, with paging,
sorting, filtering, grouping with totals, column layout, keyboard navigation,
row selection and CSV export.

The grid is generic. A config map names the source, the columns and what each
column allows, and the bthreads, SQL and HTML are all built from it. To use it in
another project, copy `data_grid/` and its stylesheet, and write a config.

### Rules

1. The browser holds one page of rows, as HTML. It never holds the result set.
2. The server owns the state: sort, filters, groups, page, column order and
   selection. The browser owns only what must react at once: the drag in
   progress and the active cell.
3. A client can name only what the config allows. No client text becomes SQL
   text.
4. All styling is through classes and CSS variables. No Tailwind and no CDN.
5. Code in `data_grid/` requires nothing from the rest of the example app. The
   demo that uses it lives in `data_grid_demo/`. A test enforces this, because it
   is what makes copying the folder work.
6. It works from both ClojureScript and Squint, like the other pages.

## Decisions made

| Question | Decision |
| --- | --- |
| Where the code lives | Inside `examples/web`, not a new module |
| Server runtime for each connection | Written here with no grid knowledge, to move into pavlov-web later (step 6 of `todo.md`) |
| First version includes | Column layout, keyboard navigation, row selection, CSV export |

## Config

```clojure
(def telemetry
  {:id      :telemetry
   :source  {:table :telemetry}          ; a view works the same way
   ;; or     {:table [:ops :telemetry]}   ; schema-qualified
   ;; or     {:sql ["select ... where tenant = ?" 42]}
   :row-key [:id]
   :columns [{:id :id       :label "Node"    :sort? true  :filter #{:=}}
             {:id :region   :label "Region"  :sort? true  :group? true
              :filter #{:= :in} :options ["east" "west" "north"]}
             {:id :latency  :label "Latency" :sort? true
              :filter #{:between :> :<} :aggregates #{:avg :max}
              :format :decimal :class "is-latency"}
             {:id :seen-at  :column :seen_at :label "Last seen"
              :sort? true :filter #{:between}}
             {:id :notes    :label "Notes"   :filter #{:contains}
              :hidden? true}]
   :sort      [[:seen-at :desc]]
   :page-size 50
   :page-sizes [25 50 100]
   :max-group-depth 3
   :count     :exact                     ; or :none for very large sources
   :selection {:max 1000}
   :export    {:max-rows 100000}
   :timeout-seconds 10})

(data-grid/make-grid telemetry
  {:datasource ds
   :dialect    :postgres
   :scope      (fn [request] [:= :tenant_id (get-in request [:session :tenant])])
   :bthreads   (fn [request] {...})})
```

- **The config is plain EDN.** The datasource and functions go in the second
  argument, so a config can live in a file.
- **Everything is off unless allowed.** A column with no `:filter` cannot be
  filtered. Aggregates and grouping work the same way.
- **Column types come from the database.** On start, `make-grid` prepares
  `select * from <source> where 1 = 0` and reads its metadata. A column that does
  not exist, or an operator that does not suit its type, fails at startup with a
  message naming the column. A Malli schema checks the config itself.
- **`:scope`** adds a condition to every query of a connection, including counts,
  groups and exports. It is where a real project puts tenant or user limits.
- **`:row-key`** makes the sort order total, so rows do not repeat or vanish
  between pages. It may be left out, for a view without a key. Selection is then
  off, and a config that asks for it is an error.
- **`:bthreads`** lets the host app add behavior without editing the grid. For
  example, one that waits on `selection-changed` and updates a detail panel. A
  rule that refuses an action must answer it, not just block it, for the reason
  in [Blocked clicks are replayed](#blocked-clicks-are-replayed).

## Architecture

```text
Browser bprogram                          Server bprogram, one per connection
----------------                          -----------------------------------
DOM event -> :data-grid/sort-clicked ---> parse against schema from config
                                          view-state bthread
                                            -> :data-grid/view-changed
                                          loading bthread
                                            -> :data-grid/query-requested
                                                 | subscriber, virtual thread
                                                 v
                                               next.jdbc
                                                 |
                                            <- :data-grid/rows-loaded
DOM op <-- one innerHTML op ------------- rendering bthread
```

### Namespaces

| File | Contents |
| --- | --- |
| `data_grid/config.clj` | Config schema, defaults, column types from metadata |
| `data_grid/events.clj` | Malli schema of client events, built from the config |
| `data_grid/view.cljc` | View state as pure functions: sort, filter, group, page |
| `data_grid/sql.clj` | View state to HoneySQL. The only place that makes SQL |
| `data_grid/db.clj` | Runs, times out and cancels queries |
| `data_grid/bthreads.cljc` | Server bthreads |
| `data_grid/html.clj` | Chassis markup |
| `data_grid/export.clj` | CSV streaming |
| `data_grid/connection.clj` | One bprogram per WebSocket. Knows nothing of grids |
| `data_grid/client.cljc` | Browser bthreads and event translators |
| `data_grid/routes.clj` | Page fragment, WebSocket and export routes |
| `data_grid_demo/` | Config, demo data, page |
| `resources/public/css/data-grid.css` | Structure and themes |

Bthreads are `.cljc` so that browser and server bthreads can be put together in
one program on the JVM and model checked.

### Server bthreads

| Bthread | Story |
| --- | --- |
| `view-state` | A user's intent changes the view. Changing a filter, sort or group returns to page 1 |
| `load-rows` | When the view changes, request its rows. Only the newest request counts |
| `count-rows` | When filters change, count. Paging and sorting reuse the count |
| `expand-group` | Opening a group loads its first children. "Show more" loads the next |
| `selection` | Track selected keys across pages, up to `:max` |
| `export` | Turn the current view into a one-time download link |
| `render-*` | Turn facts such as `rows-loaded` into DOM ops. Only these know selectors |

### Browser bthreads

| Bthread | Why it cannot be on the server |
| --- | --- |
| `resize-column` | Must follow the pointer. Sends the width once, on release |
| `drag-column` | Drop marker during the drag. Sends the new order on drop |
| `active-cell` | Arrow keys must move focus at once, and focus must survive a new page |
| `connection-status` | The server cannot report its own absence |
| `resume` | After a reconnect, sends back the last view the server confirmed |

Everything else is forwarded to the server.

### Events

- Client to server: `sort-clicked`, `filter-changed`, `filters-cleared`,
  `group-toggled`, `group-expanded`, `group-collapsed`, `more-children`,
  `page-requested`, `page-size-changed`, `column-moved`, `column-resized`,
  `column-visibility-toggled`, `row-toggled`, `page-selection-toggled`,
  `export-clicked`, `resume`.
- Inside the server: `view-changed`, `query-requested`, `rows-loaded`,
  `query-failed`, `count-loaded`, `selection-changed`.
- Server to client, besides DOM ops: `page-shown`, `view-confirmed`.

All are in the `:data-grid/` namespace and carry `:grid/id`. The first version
supports one grid per page. The ID is there so that several can be added without
renaming anything.

`selection-changed` contains the row keys as database values. It is the hook for
the host app.

## Problems the design must handle

### Blocked clicks are replayed

Blocking user events while a query runs, or while offline, looks like the natural
use of Pavlov. It is wrong here: a blocked external event is kept, and is selected
once the block ends. We tested this. Clicks made during an outage would all fire
on reconnect.

- While loading, nothing is blocked. A new intent replaces the running query.
- While offline, the grid is marked `inert`, so no events arise. It must not use
  the example's `make-forward-events-bthread`, which keeps events while offline.

### Results that arrive late

Each query has a `:request/id`. `load-rows` waits with
`{:wait-where {:data-grid/rows-loaded {:request/id id}}}`, so an older result
matches nothing and is dropped. The older statement is also cancelled, so quick
typing in a filter does not pile up work on the database.

### Clicks on a page that has gone

A click can cross with a new page on the wire. Each rendered page has a number,
and rows and groups are addressed as page number plus position. The server keeps
the real keys for the current page, and ignores other page numbers. So keys of
any type or width never go through the browser.

### Safety

- Identifiers come from the config, looked up by column ID. An unknown ID is
  rejected by the event schema, and the SQL compiler throws if it sees one.
- Values are parsed to the column's type and sent as parameters. Bad input shows
  an error on that filter and runs no query.
- `%` and `_` in a "contains" filter are escaped.
- Chassis escapes cell contents. Tests include markup in data and in labels.
- Database error messages are logged. The browser gets a general one.
- The WebSocket checks the origin, as the other examples do. Authentication
  belongs to the host app, as middleware on the grid's routes.
- The grid only builds `select`. We cannot rely on read-only connections, because
  DuckDB's driver refuses them, so the README will advise a read-only role.

## SQL

We ran the main query shapes through next.jdbc on 1,000,000 rows without indexes,
on DuckDB 2.0.1 and PostgreSQL 16. One run each, so these are rough:

| Query | DuckDB | PostgreSQL |
| --- | --- | --- |
| First page, sorted | 25 ms | 100 ms |
| Page at offset 900,000 | 113 ms | 3,085 ms |
| Count with a filter | 6 ms | 64 ms |
| Group with count, sum, average | 8 ms | 81 ms |
| Cancel after 300 ms | works | works |
| Timeout after 1 s | works | works |

What follows from that:

- **Paging uses `limit` and `offset`.** It supports jumping to any page and any
  sort. Deep pages are slow on PostgreSQL, but the timeout limits the damage.
  Keyset paging can come later.
- **The count is a separate query**, so rows do not wait for it. With
  `:count :none`, the grid fetches one extra row to know if there is a next page.
- **Values must have the right type.** PostgreSQL refuses to compare an integer
  column with a string, while DuckDB accepts it. DuckDB alone would hide this.
- **Column metadata is available without running the query** on both.
- **Aggregates need aliases**, because the default names differ.

Source queries are wrapped as `select ... from (<source>) as src`, so a query, a
table and a view take the same path.

### Other databases

next.jdbc connects to many databases, but SQL differs between them: quoting,
`nulls last`, `limit`, and the text type used in casts. These go in one small
dialect map, and a project can pass its own. **We will claim support only for
DuckDB and PostgreSQL**, which the tests run. MySQL and SQLite should need a
dialect entry. SQL Server and Oracle also need different paging.

## Grouping

- Choose up to `:max-group-depth` columns, by dragging a header to the group bar
  or from the column menu.
- The page then lists groups of the first column, each with its count and
  aggregates. Paging counts these top-level groups.
- Opening a group loads the next level, or its first rows, inside the page. "Show
  more" adds the next batch. Closed groups cost nothing.
- The aggregates are computed by the database over the whole group, not over the
  rows shown.
- `null` is a group of its own, and is matched with `is null`.

## Look and theming

- Structure and theme are in separate cascade layers, so a host's own CSS wins
  without `!important`.
- A theme is a set of variables on `.data-grid`:

  ```css
  .data-grid[data-theme="cyber"] {
    --dg-bg: #0e0e0e;
    --dg-accent: #8ff5ff;
    --dg-accent-alt: #ff6b98;
    --dg-ok: #8eff71;
    --dg-glow: 0 0 24px rgb(143 245 255 / 0.18);
    --dg-row-height: 34px;
  }
  ```

- **Cyber** is the default: near-black panels, cyan and magenta edges, glowing
  active cell, a scan line across the grid while a query runs, and monospaced
  figures. It uses the palette of the existing pages.
- **Paper**, a plain light theme, ships too. It proves that theming works, and is
  a sensible start for a business app.
- `:class` on the grid and on columns is added to the generated classes. State is
  in attributes, such as `aria-sort` and `aria-selected`, so CSS can use it.
- Column widths are one `grid-template-columns` variable on the grid's root, so a
  resize is one DOM op, not one per cell.
- `prefers-reduced-motion` turns the scan line and glow transitions off.
- Fonts fall back to system ones. The grid loads nothing from other sites.

## Accessibility and keys

`role="grid"`, with `aria-rowcount`, `aria-colcount`, `aria-sort`, and one tab
stop.

| Key | Action |
| --- | --- |
| Arrows, Home, End | Move the active cell |
| Page Up, Page Down | Previous or next page, keeping the column |
| Enter on a header or group | Sort, or open and close |
| Space on a row | Select |

Column resize and reorder also get column menu entries, because a drag cannot be
done from a keyboard.

## CSV export

1. `export-clicked` makes the server store the current view under a random token,
   which works once and expires after a minute.
2. The browser downloads `/data-grid/:id/export/:token` as an ordinary GET.
3. The server streams rows as it reads them, up to `:max-rows`.

It has all matching rows, not just the page, with the visible columns in their
order. Grouped views export the underlying rows. Text starting with `=`, `+`, `-`
or `@` is prefixed with a quote, so that a spreadsheet does not run it as a
formula. PostgreSQL streams only with autocommit off and a fetch size set, so a
test must check memory use there.

## Changes outside the grid

| Where | Change |
| --- | --- |
| `examples/web/deps.edn` | Add next.jdbc, HoneySQL and `duckdb_jdbc`. The DuckDB jar is 81 MB. The published library does not get it |
| `client/runtime.cljs` | Accept extra DOM event names, translators and `:prevent-default?`. The library already supports these. The runtime does not pass them on |
| `client/main.cljs`, `routes.clj` | Register the demo page |
| `devenv.nix` | Add the DuckDB command line, and `libstdc++` for the JVM |
| Root `deps.edn` | Add `pavlov-devtools` to `:test`, for model checks |
| CI | Add a PostgreSQL service to the JVM job |

The published library should need no changes.

**Nix risk:** DuckDB's native library needs `libstdc++.so.6`, and this shell
deliberately has no C++ toolchain, so DuckDB will probably fail to load at first.
The fix is likely `LD_LIBRARY_PATH` set for the `clj` process alone. This is the
first thing to try in phase 0.

## Demo

`/data-grid` shows 1,000,000 rows of made-up network telemetry, produced by one
DuckDB `create table` statement. That took about a quarter of a second in our
test. Each server process gets its own temporary file, because DuckDB lets only one
process write to a file, and the browser tests run beside the dev server.

`/data-grid-orders` uses a different config, over a query with a join, in the
Paper theme. It exists to prove that nothing depends on the telemetry table.

## Tests

- **SQL:** each view state gives the expected rows on DuckDB. The same tests run
  on PostgreSQL when `PG_TEST_URL` is set, as it is in CI.
- **Generated views:** for random valid view states, walking through the pages
  returns every matching row exactly once.
- **Bad clients:** unknown columns, forbidden operators, wrong types, SQL in
  values, and old page numbers.
- **Model checks:** browser and server bthreads together, with a database and
  network that can delay, reorder and fail:
  - rows from an old request are never shown after a newer request
  - the grid never stays in a loading state
  - after a reconnect, the grid shows the last confirmed view
- **Browser:** the main paths in Chrome, for both compilers.

## Phases

Each ends with something that runs, with all suites passing.

- [ ] **0. Setup.** DuckDB loads in devenv and CI. Demo data. A page listing 50
      rows over a WebSocket, with the connection runtime.
- [ ] **1. Config and paging.** Config checks, column types, SQL compiler, count,
      page controls, cancelling, timeouts, errors. PostgreSQL in CI.
- [ ] **2. Sorting and filtering.** Including sorting by several columns.
- [ ] **3. Look.** Cyber and Paper themes, loading, empty and error states.
- [ ] **4. Grouping.** Group bar, lazy children, aggregates.
- [ ] **5. Browser bthreads.** Column resize, reorder and hide. Active cell.
      Offline and resume.
- [ ] **6. Selection and export.**
- [ ] **7. Reuse.** Second demo, model checks in full, and a README on using the
      grid in another project.

The model for late results is written in phase 1, with the behavior it checks.

## Later

Editing cells, live updates when data changes, several grids on a page, keyset
paging, endless scrolling, search across columns, filter lists read from the data,
pivoting, saved views and views in the URL, pinned columns, shift-click ranges.
