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

### The first load is a query like any other

The server puts the view's first query in the page's HTML, next to an empty grid. When
the page opens, the browser sends that query. So the page does not wait for the
database, and there is only one way to load rows.

### A page can have several grids

Every event has a `:grid/id`, and each grid has its own query bthread. The ID is not
the view's name, because two grids can show the same view. It is not in the query
either, because it says where the rows go, not which rows to find.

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

### The query and result models are in the code

`src/pavlov_web_data_grid/schema.clj` defines their shape. `example_queries.cljc` and
`example_results.cljc`, in `test/pavlov_web_data_grid`, explain each part. This is
what they do not say:

- **Columns.** Showing, hiding or moving a column changes the query and updates the
  page. Backends fetch only the columns they need: the visible ones, and those
  the rows are grouped by. The view lists every column, so the server can draw the
  column picker.
- **Filters.** Changing a column's filter replaces its entry, and clearing it
  removes the entry. The UI shows when a hidden column is filtered. Filters do not
  nest, and cannot say "overdue, or urgent", because those are two columns. We will
  add that only if we need it.
- **Collapsed groups.** Collapsing a group hides its rows with a class and updates
  the query, but sends nothing. The next request carries the list, and the server
  draws those groups already collapsed, so a page may show fewer rows than its page
  size. Changing the grouping clears the list, because the old paths mean nothing
  then.

### A view is data too

The query says what the user is asking for. The **view** says what they can ask for,
and where the rows come from. `:query/name` picks the view.

One event carries both. The backend already has its data source (below), so it needs
nothing else to produce a result:

```clojure
{:type       :grid/run-query!
 :grid/id    "my-tasks"
 :request-id 7
 :view       {...}     ; from the server
 :query      {...}}    ; from the browser
```

So a new grid is a new piece of data, not new bthreads. The view stays on the server.
The browser sends only the view's name, and never learns the database type or the SQL.

The view never changes while someone uses the grid. The query changes with every
click. The server makes the first query by copying the view's defaults:

| In the view (fixed) | In the query (current) |
|---|---|
| `:view/default-sort`: the order at first | `:query/sort`: the order now |
| `:visible :default`: the column is shown at first | `:query/columns`: the columns shown now |
| `:view/page-size`: the size at first, and the most allowed | `:query/page-size`: the size now |

### A data source says what each type of column can do

The **data source** describes a database: which operators and aggregates go with which
types. Postgres may have `:contains` for text, while another database does not. Every
view of the same database shares it, so it is not part of the view.

The view gives a column its type, and the data source gives that type its operators:

```
view:         :title is :text
data source:  :text can be compared with :=, :not= and :contains
so:           a filter on the title offers =, not = and contains
```

It is used in three places: to draw the choices in a filter, to reject a query that
uses an operator the type does not have, and by the backend, which translates each
operator it lists. Each backend comes with a data source, which an application can
add to.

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
  exist, or how many rows a page may have.
- The view says which columns exist and what can be done with each. A query that asks
  for anything else is rejected, so column names from the browser never go straight
  into a database query. Values are always parameters.
- The data source says which operators and aggregates each type of column has. A
  backend can add its own, such as `[:contains "launch"]`, without changing shared
  code. Any others are rejected.
- Dates travel as ISO strings, because Squint does not print dates as readable
  EDN.
- `pavlov-web-data-grid.schema` is the only namespace that requires Malli.
- We do not plan to run Malli in the browser. JVM tests check the client
  bthreads' events against the same schemas.

### Results for an old query are never shown

Typing `re`, then `rep`, sends two requests, and the first may be answered last.
Each request has an ID, and the client ignores answers to any but the latest. No
event is needed for that: the bthread that applies the answers knows the latest ID.

The client also cancels the request it replaces, with `:grid/cancel-query!`, so that
the database can stop early. That only saves work. The old answer may already be on
its way, so the ID is still checked.

### Bthreads decide what a click on a heading does

`:grid/sort-toggled` says only which column was clicked. A bthread knows the current
sort, and works out the next one. Clicking a column sorts it ascending, then
descending, then not at all. A newly clicked column is added after those already
sorted:

```
click Due         due ascending
click Estimate    due ascending, then estimate ascending
click Estimate    due ascending, then estimate descending
click Due         due descending, then estimate descending
click Due         estimate descending
```

Any of these goes back to page 1, because page 3 of a new order is unrelated rows.

The bthread that holds the query does this with plain functions, in `query_change.cljc`.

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

Bthreads are tested with one model check for the whole grid, in
`test/pavlov_web_data_grid/model`. Loading, sorting, filtering and the rest are checked
together, because they can affect one another:

- `scenarios` has the stories that must be possible, such as the first load. A new
  feature adds its scenarios here.
- `safety` has what must never happen, such as applying an old answer.
- `progress` has what must always happen in the end, such as submitting the query after
  a send.
- `environment/incoming` stands in for the user, and `environment/state` for the
  database.
- `check_test` runs the client's and the server's bthreads with all of these.

Plain functions have unit tests. Real databases, SSE and the browser have integration
tests.

### 1. Query model

- [x] **Query**: the data structure every backend translates.
- [x] **Result**: the rows, the aggregates and whether there is another page, which every
      backend returns, and the total if it has one.
- [x] Malli schemas for both (`schema.clj`), with examples of each. Queries are also
      tested as Squint sends them.

Rows are a plain list, even when they are grouped. The work is split:

- The backend sorts by the grouped columns first, and calculates the aggregates. It
  has to, because only it sees the rows on other pages.
- One shared function on the server turns the list into groups for every renderer.

A backend can give an exact total, an estimate, or neither, because counting every
matching row can be slow, for example in Postgres. The UI must work without a total.
It uses `:result/more?` to decide whether the Next button is enabled.

Aggregates are not a map from path to values, because Squint turns map keys into
strings: `["Website redesign" "open"]` becomes `"Website redesign,open"`.

### 2. Views and data sources

These come before the domain events, because at least one event carries the view.

- [x] The view data structure. It says:
  - the name of its data source
  - the base query, such as SQL or an Elasticsearch index. Only the backend reads it.
  - every column, with its label and type
  - which columns can be shown, and which are shown at first
  - which columns can be sorted, filtered, grouped and aggregated
  - the default sort, the default page size and the largest page size
- [x] The data source data structure. It says:
  - the database type, which picks the backend
  - each column type, with its operators and aggregates
  - the label of each, and how many values each operator takes
- [x] Examples of both, with comments.
- [x] Malli schemas for both.
- [x] The first query for a view: what a user sees when they open it (`query.clj`).
- [x] Checking a query against its view and data source (`query.clj`). It does not
      check the values in filters.

`example_views.clj` and `example_data_sources.clj`, in `test/pavlov_web_data_grid`,
explain each part.

Connection details and passwords are not in either structure. They go to the IO
handlers.

### 3. Domain events

- [x] Events that change the query, such as columns, sort, filter, search,
      group and page.
- [x] Sending the query, and rejecting it.
- [x] The events between the grid and a backend. This is the extension contract: a
      backend handles `:grid/run-query!`, and answers with `:grid/query-succeeded` or
      `:grid/query-failed`. If the result has `:result/total-pending?`, then
      `:grid/total-counted` or `:grid/total-failed` follows.
- [x] The event that carries the drawn HTML.
- [x] A Malli schema for each event (`schema.clj`), with examples
      (`example_events.clj`).
- [x] Cancelling a request that a newer one replaces.

### 4. Happy paths

- [x] First load, from `:grid/send` to the DOM ops, with a stand-in backend that
      answers with the example results. It needs four bthreads:
  - browser: hold the query, and submit it
  - browser: apply the answer to the latest request
  - server: check the query, then run it or reject it
  - server: draw the result
- [x] Sort.
- [x] Change page.
- [x] Filter a column, replace its filter, filter a second column, clear one filter, and
      clear them all.
- [ ] One scenario for each: search, group, collapse a group, aggregate, change page size,
      and show, hide or move a column.
- [ ] A total that arrives after the rows.
- [x] Sort by a second column, and stop sorting by the first.
- [x] A new sort goes back to page 1.
- [x] Setting or clearing a filter goes back to page 1.
- [ ] A new search, grouping or page size goes back to page 1.
- [x] A model check of the client and server bthreads together, with stand-ins for the
      user and the database. Each item above adds its scenario to it.
- [ ] A stand-in for the transport in the model check, which can deliver the answers to
      different requests in any order.

### 5. Sad paths

- [ ] No rows match.
- [ ] The query is invalid. It is already rejected, but the user is not told yet.
- [ ] The query names a view that does not exist. Today this stops the bprogram.
- [ ] The page is past the end, or deeper than the backend can go.
- [ ] The database fails or takes too long.
- [ ] The rows arrive, but the total fails.
- [ ] The connection drops before or during the answer.
- [ ] An old answer arrives after a newer request.
- [ ] The model check proves that an old answer is never shown, and that a request
      always ends in an answer or a visible failure.

### 6. Backends

- [ ] Rejecting filter values that do not fit the column's type, such as "tomorrow"
      for a date.
- [ ] In memory, to try the contract and to develop without a database.
- [ ] Contract tests that every backend runs.
- [ ] Postgres.
- [ ] DuckDB tables, then Parquet files.
- [ ] Elasticsearch. By default it refuses normal paging past 10,000 rows.
- [ ] Generated tasks to load into each, and a way to start each in development
      and CI.

A grouped column is sorted like any other. The only difference is that it comes
first in the sort, which keeps each group's rows together across pages. Grouped by
project and sorted by due date, the SQL is `ORDER BY project, due, id`. If the user
sorts project descending, it is `ORDER BY project DESC, id`.

Sorting always ends with a unique field. Otherwise, rows with the same due date
could repeat or go missing between pages.

### 7. Frontend

- [ ] Turning HTML attributes into event keys: `pavlov-grid-id` arrives as
      `:pavlov-grid-id`, and has to become `:grid/id`.
- [ ] The query bthread, and the behaviors that cause `:grid/send`.
- [ ] Temporary states: loading, failed, disconnected.
- [ ] The shared function that turns rows into groups.
- [ ] Renderer 1: a filter on each column.
- [ ] Renderer 2: all filters in one dropdown.
- [ ] Redraw results without replacing the input the user is typing in.
- [ ] Adding and removing classes. DOM ops cannot call `classList.add` today: they
      reach only direct members of an element, and setting `className` replaces
      every class. Proposal: let an op's `:member` be a path in `pavlov-web`.

### 8. SSE bridge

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

### 9. Style

- [ ] Stable class names, and CSS custom properties for the theme.
- [ ] Two themes that differ only in CSS.
- [ ] Keyboard use, focus, and labels for screen readers.
