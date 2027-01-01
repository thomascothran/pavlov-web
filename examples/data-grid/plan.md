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
   the columns, sort, filter, grouping, aggregates, global search, page, page size
   and so on. Every backend translates that structure into its own queries.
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
<button pavlov-on-click=":grid/sort-toggled" pavlov-column="due">Due</button>
```

Renderers are separate from the bthreads that decide what happens.

### One client bthread holds the query

One bthread listens for the events that change the query, and holds the result.
When it gets the send event, it requests the page with the whole query. Because
every request has the whole query, two quick changes cannot lose one another:

```
:grid/sort-toggled  {:column :due}             query now sorts by due
:grid/filter-set    {:column :status ...}      query now sorts and filters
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
group at every level, and for all matching rows. Without it, they cover all
matching rows.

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

### The query lists its columns

`:query/name` says which table or view the grid is showing, such as `:tasks`.

`:query/columns` holds the visible columns, in order. Showing, hiding or moving a
column changes the query and updates the page. Backends fetch only the columns
they need: the visible ones, those the rows are grouped by, and the row's ID.

The server also needs a list of every column there is, with labels, to draw the
column picker. That list is for drawing. It does not decide which queries are valid.

### Filters are kept by column

`:query/filters` is a map from a column to its filter. The filter is a vector that
starts with `:all-of` or `:any-of`, followed by the conditions. A row must match
the filter of every column in the map:

```clojure
{:status [:any-of [:= "open"] [:= "blocked"]]
 :due    [:all-of [:>= "2027-01-01"] [:< "2027-02-01"]]}
```

Changing a column's filter replaces its entry, and clearing it removes the entry.
Hiding a column keeps its filter, and the UI shows that a hidden column is
filtered.

"Not" is an operator: `[:all-of [:not= "done"] [:not= "cancelled"]]`.

Filters do not nest, and cannot say "overdue, or urgent", because those are two
columns. We will add that only if we need it.

### The query lists the collapsed groups

`:query/collapsed` is a list of paths. Here, one whole project is collapsed, and
only the open tasks of another:

```clojure
[["Mobile app"]
 ["Website redesign" "open"]]
```

A path is needed because many projects have an "open" group.

Collapsing a group hides its rows with a class and updates the query, but sends
nothing. The next request carries the list, and the server draws those groups
already collapsed. Backends ignore it, so a page may show fewer than 25 rows.
Changing the grouping clears the list, because the old paths mean nothing then.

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
- The schemas check only shape: that a filter is `:any-of` or `:all-of` and its
  conditions, for example. They do not know which columns, operators or aggregates
  exist, or how many rows a page may have. The page size limit is configuration.
- Each backend decides which columns, operators and aggregates it supports, so it
  can add its own, such as `[:contains "launch"]`, without changing shared code. It
  looks each one up and rejects what it does not have, so names from the browser
  never go straight into a query. Values are always parameters.
- Dates travel as ISO strings, because Squint does not print dates as readable
  EDN.
- `pavlov-web-data-grid.schema` is the only namespace that requires Malli.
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

- [x] **Query**: the data structure every backend translates.
- [ ] **Page**: the rows, groups, aggregates and total that a backend returns.
- [x] Malli schema for the query (`schema.clj`), tested with data as Squint sends it.
- [ ] Malli schema for the page.

The query is settled. `test/pavlov_web_data_grid/example_queries.cljc` explains each
part, and has an example of each state for the tests to use. This one has everything:

```clojure
{:query/name       :tasks
 :query/columns    [:title :status :due]
 :query/search     "launch"
 :query/filters    {:status [:any-of [:= "open"] [:= "blocked"]]
                    :due    [:all-of [:< "2027-02-01"]]}
 :query/group-by   [{:column :project} {:column :status}]
 :query/aggregates [{:op :max :column :due}
                    {:op :sum :column :estimate}]
 :query/collapsed  [["Website redesign" "open"]]
 :query/sort       [{:column :due :direction :asc}]
 :query/page       1
 :query/page-size  25}
```

Rows are grouped by the column's value. Each grouping is a map, so that options
such as `:by :month` can be added later.

To settle:

- **How does a page represent its aggregates?** Proposal: a list of
  `[path values]` tuples. The values are in the same order as `:query/aggregates`,
  and the empty path is all matching rows:

  ```clojure
  :page/aggregates
  [[[]                          ["2027-03-01" 45]]
   [["Website redesign"]        ["2027-02-10" 30]]
   [["Website redesign" "open"] ["2027-02-10" 20]]]
  ```

  A map from path to values would not survive Squint, where map keys become
  strings: `["Website redesign" "open"]` becomes `"Website redesign,open"`.

A grouped column is sorted like any other. The only difference is that it comes
first in the sort, which keeps each group's rows together across pages. Grouped by
project and sorted by due date, the SQL is `ORDER BY project, due, id`. If the user
sorts project descending, it is `ORDER BY project DESC, id`.

Sorting always ends with a unique field. Otherwise, rows with the same due date
could repeat or go missing between pages.

### 2. Domain events

- [ ] Events that change the query, such as columns, sort, filter, search,
      group and page. A new filter, search, grouping or page size goes back to
      page 1.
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

- [ ] A configured limit on the page size.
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
- [ ] The list of columns and labels that the renderers draw from.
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
