# Data grid example: plan

An example data grid in `examples/data-grid`. It can sit on any database, have
different UIs, and use different transports. The running example is a list of
tasks, which can be grouped by project.

## Constraints

These hold for every step.

1. **Pavlov idioms.** Use the Pavlov skills. Prefer linear `b/scenario`s that
   tell a story, with literal bids. Both frontend and backend are bprograms.
2. **Solon.** New code passes `solon.edn`, with Jev through TypeSafe. Run it at
   the end of every step.
3. **Any backend.** A backend is an extension made of bthreads. We ship Postgres,
   DuckDB (its own tables, and Parquet files) and Elasticsearch.
4. **The frontend does not know the database.** One query data structure holds
   the sort, filter, grouping, aggregates, global search, page, page size and so
   on. Every backend translates that structure into its own queries.
5. **Any UI.** For example, one UI has a filter on each column, and another has
   all the filters in one dropdown.
6. **Any transport.** The default is SSE: the server sends its response, then
   closes. WebSockets, or anything else, can replace it.
7. **Squint on the frontend.** The browser program is compiled with Squint.
8. **A thin frontend.** It holds the query, makes sure it is sent, debounces and
   throttles, and shows temporary states. The server does all the work it can.
9. **Themeable.** Style is separate from structure and behavior, and is changed
   with CSS.

## Decisions

### The server renders

The server turns results into HTML and sends DOM ops. The client does not render.
It may add or remove classes, for example while a request is loading.

A UI is therefore a server-side renderer. Its HTML names the events that the
controls cause, so the client program is the same for every UI:

```html
<button pavlov-on-click=":grid/sort-toggled" pavlov-field="due">Due</button>
```

Renderers are separate from the bthreads that decide what happens.

### One client bthread holds the query

One bthread listens for the events that change the query, and holds the result.
When it gets the send event, it requests the page with the whole query. Because
every request has the whole query, two quick changes cannot lose one another:

```
:grid/sort-toggled  {:field :due}              query now sorts by due
:grid/filter-set    {:field :status ...}       query now sorts and filters
:grid/send                                     both are sent
```

What causes `:grid/send` is a separate behavior. Column filters can send shortly
after the last change. A dropdown can send when the user clicks Apply.

The server keeps no query between requests.

### Grouping and aggregates are separate

- **Grouping** arranges rows by one or more fields: tasks by project, then by
  status.
- **Aggregates** calculate a value: the latest due date, or the total estimate.

Either works without the other. With grouping, aggregates are calculated for each
group. Without it, they cover every row that matches.

### A page counts rows, not groups

A page of 25 has up to 25 tasks, however many projects they fall under. Rows are
sorted by their groups first. A group that continues on the next page shows its
headings again:

```
Page 1                          Page 2
Website redesign                Website redesign
  Open                            Open
    tasks 1 to 25                   tasks 26 to 30
                                  Done
                                    tasks 31 to 50
```

Aggregates for a group cover the whole group, not only the rows on the page.

### Filters nest with `:all-of` and `:any-of`

These read as they would in a UI ("match all of these", "match any of these").
For example, open tasks that are either overdue or urgent:

```clojure
[:all-of
 [:= :status "open"]
 [:any-of
  [:< :due "2027-01-01"]
  [:= :priority "urgent"]]]
```

### Backends may answer differently

The same query may give different results on different backends. For example,
searching for `proj` may find "Project" in Postgres but not in Elasticsearch,
and nulls may sort first in one and last in another.

What backends share is the contract: the query they accept, the events they
answer with, and the shape of those events. Tests shared by all backends check
only the contract. Each backend's own tests check its results.

### Malli validates and conforms events

- The server conforms and validates each event from the browser before acting on
  it. An invalid event gets a rejection that the user can see.
- Squint has no keywords, so `:due` arrives as `"due"`. Conforming restores it.
- The query's schema is built from the grid description (below). An unknown
  field, or an operator its type does not allow, is rejected, so field names from
  the browser never reach a query unchecked. Values are always parameters.
- Dates travel as ISO strings, because Squint does not print dates as readable
  EDN.
- We do not plan to run Malli in the browser. JVM tests check the client
  bthreads' events against the same schemas.

### Results for an old query are never shown

Typing `re`, then `rep`, sends two requests, and the first may be answered last.
Each request has an ID. The client ignores answers to any but the latest, and
cancels the request it replaces. The server then cancels the database query if
it can.

### Bthreads describe IO, and handlers do it

A backend's bthreads turn the query into data, such as a SQL vector or an
Elasticsearch body. A `pavlov.io` handler runs it and reports the outcome. The
bthreads can then be model-checked without a database.

### Code layout

- This example has its own `deps.edn`, so the database drivers stay out of
  `examples/web`.
- Client bthreads are `.cljc`, so that the JVM model checker can check them
  together with the server's. Only code that touches the browser is `.cljs`.

## Out of scope

Editing cells, exporting, and live updates.

## Steps

Each step ends with its tests and Solon passing, and a review before the next.

### 1. Query model

- [ ] **Grid description**: the fields, with their types, labels, and whether
      each can be sorted, filtered, grouped or aggregated. It belongs to the
      server, and renderers and schemas are built from it.
- [ ] **Query**: the data structure every backend translates.
- [ ] **Page**: the rows, groups, aggregates and total that a backend returns.
- [ ] Malli schemas for all three, tested with data as Squint sends it.

A first sketch of the query, to be settled in this step:

```clojure
{:query/search     "launch"
 :query/filter     [:all-of
                    [:= :status "open"]
                    [:any-of
                     [:< :due "2027-01-01"]
                     [:= :priority "urgent"]]]
 :query/group-by   [:project :status]
 :query/aggregates [{:op :max :field :due}
                    {:op :sum :field :estimate}]
 :query/sort       [{:field :due :direction :asc}]
 :query/page       1
 :query/page-size  25}
```

To settle:

- **How does one control replace its own filter?** When the status column changes
  from "open" to "done", something must find the old condition in the nested
  filter. Proposal: `:query/filters`, a map from a name to a filter, where all of
  them must match. The status column replaces only `:status`, and a filter builder
  keeps its whole nested filter under one name.
- **How is "not" written?** Proposal: `:none-of`, beside `:all-of` and `:any-of`.
- **How are groups ordered, and can dates be grouped by month?** Proposal: each
  grouping is a map, such as `{:field :due :by :month :direction :desc}`. Ordering
  groups by an aggregate is left out at first.
- **Which levels get aggregates?** Proposal: every level, and all matching rows:
  for each status in a project, for each project, and overall.
- **Does collapsing a group change the query?** Proposal: no. It adds a class that
  hides the rows, so a page may show fewer than 25.

Sorting always ends with a unique field. Otherwise, rows with the same due date
could repeat or go missing between pages.

### 2. Domain events

- [ ] Events that change the query, such as sort, filter, search, group and page.
      A new filter, search, grouping or page size goes back to page 1.
- [ ] Sending, and the answers: page found, total counted, rejected, failed.
- [ ] The events between the grid and a backend. This is the extension contract.
- [ ] The events between the grid and a transport.
- [ ] A Malli schema for each event.

### 3. Happy paths

- [ ] One scenario for each: first load, sort, filter, search, group, aggregate,
      change page, change page size, clear filters.
- [ ] A model check of the client and server bthreads together, with stand-ins for
      the user, the backend and the transport.

### 4. Sad paths

- [ ] No rows match.
- [ ] The query is invalid.
- [ ] The page is past the end, or deeper than the backend can go.
- [ ] The database fails or takes too long.
- [ ] The rows arrive, but the total fails.
- [ ] The connection drops before or during the answer.
- [ ] An old answer arrives after a newer request.
- [ ] The model check proves that an old answer is never shown, and that a request
      always ends in an answer or a visible failure.

### 5. Backends

- [ ] In memory, to try the contract and to develop without a database.
- [ ] Contract tests that every backend runs.
- [ ] Postgres.
- [ ] DuckDB tables, then Parquet files.
- [ ] Elasticsearch. By default it refuses normal paging past 10,000 rows.
- [ ] Generated tasks to load into each, and a way to start each in development
      and CI.

### 6. Frontend

- [ ] The query bthread, and the behaviors that cause `:grid/send`.
- [ ] Temporary states: loading, failed, disconnected.
- [ ] Renderer 1: a filter on each column.
- [ ] Renderer 2: all filters in one dropdown.
- [ ] Redraw results without replacing the input the user is typing in.
- [ ] Adding and removing classes. DOM ops cannot call `classList.add` today: they
      reach only direct members of an element, and setting `className` replaces
      every class. Proposal: let an op's `:member` be a path in `pavlov-web`.

### 7. SSE bridge

- [ ] Server: run a bprogram for each request, send each answer as it is ready,
      then close. Rows can arrive before a slow total.
- [ ] Client: send with `fetch` and read the stream as it arrives. `EventSource`
      does not fit: it cannot POST, and it reconnects when the server closes, which
      would run the query again. Pavlov Web's Fetch handler does not fit either,
      because it waits for the whole body.
- [ ] Cancel from the browser through to the database.
- [ ] Use the existing `:pavlov.web.server/send-event` and
      `:pavlov.web.server/event-received` events, so that the WebSocket connection
      can be swapped in. Show that with a test.
- [ ] Browser tests of both UIs.

### 8. Style

- [ ] Stable class names, and CSS custom properties for the theme.
- [ ] Two themes that differ only in CSS.
- [ ] Keyboard use, focus, and labels for screen readers.
