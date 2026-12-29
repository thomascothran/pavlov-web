# Data Grid Plan

Status: phases 0 to 6 and 7a are done, and phase 7b is next. See [Phases](#phases).

This describes the finished grid. What exists so far is the core, with the features
`resume`, `conditions`, `sorting`, `filtering`, `counting`, `paging`, `columns`,
`selection`, `copying`, `exporting`, `grouping` and `open-groups`, and the
[browser's bthreads](#browser-bthreads).

## Goal

A grid over any table, view or query that next.jdbc can read, with paging,
sorting, filtering, grouping with totals, column layout, keyboard navigation,
row selection, copying and CSV export.

The grid is generic. A config map names the source, the columns and what each
column allows, and the bthreads, SQL and HTML are all built from it. To use it in
another project, copy `src/pavlov_data_grid/` and its stylesheet, and write a config.

### Rules

1. The browser holds one page of rows for each grid, as HTML. It never holds the
   result set.
2. The server owns the state: sort, filters, groups, page, column order and
   selection. The browser owns only what must react at once, which is the drag in
   progress and the active cell, and the widths of columns, which depend on its window.
3. A client can name only what the config allows. No client text becomes SQL
   text.
4. All styling is through classes and CSS variables. No Tailwind and no CDN.
5. Code in `pavlov_data_grid/` requires nothing from the demo that uses it, which
   lives in `pavlov_data_grid_demo/`. A test enforces this, because it
   is what makes copying the folder work.
6. Its browser code is compiled with Squint only.
7. Each feature is a module of small bthreads. Features share events and nothing
   else. See [Modules](#modules).

## Decisions made

| Question | Decision |
| --- | --- |
| Where the code lives | Its own app, `examples/data-grid` |
| Server runtime for each connection | Written here with no grid knowledge, to move into pavlov-web later (step 6 of `todo.md`) |
| First version includes | Column layout, keyboard navigation, row selection, copying, CSV export |
| Databases | DuckDB and PostgreSQL are supported and tested. Others need a dialect entry |
| Paging with groups | The main pager counts top-level groups. Each open group has its own pager. Any group can be focused |
| Bthreads | Split by feature, and coupled only through events |
| Grids on a page | Any number, from phase 0. They may be linked, as in a master and detail view |
| Page refresh | Sort, filters, grouping, page and columns are kept in the URL |
| Custom cells | A render function for a column, returning Hiccup |
| Where filters go | A row of controls under the headings, always in view |
| Empty values in a sort | Last, in either direction |
| Several filters on a column | Yes, joined by "and" or "or". Before grouping |
| Grouping | In three steps: groups, then large groups, then dragging |
| Copying | Selected rows, or else one cell, to paste into a spreadsheet. Pasting into the grid needs editing, which is for later |
| Moving and hiding columns | With CSS. Every row has all columns, so it needs no query |

## Config

```clojure
(def telemetry
  {:label   "Telemetry"                  ; for screen readers
   :class   "is-wide"                    ; for your own CSS
   :source  {:table :telemetry}          ; a view works the same way
   ;; or     {:table [:ops :telemetry]}   ; schema-qualified
   ;; or     {:sql ["select ... where tenant = ?" 42]}
   :row-key [:id]
   :columns [{:id :id       :label "Node"    :sort? true  :filter #{:=}}
             {:id :region   :label "Region"  :sort? true  :group? true
              :filter #{:in} :options ["east" "west" "north"]}
             {:id :latency  :label "Latency" :sort? true
              :filter #{:between :> :<} :aggregates [:avg :max]
              :format "#,##0.0" :class "is-latency"}
             {:id :seen-at  :column :seen_at :label "Last seen"
              :sort? true :filter #{:between}}
             {:id :notes    :label "Notes"   :filter #{:contains}
              :hidden? true}]
   :sort      [[:seen-at :desc]]
   :page-size 50
   :page-sizes [25 50 100]
   :max-group-depth 3
   :group-page-size 50
   :max-open-groups 10
   :count     :exact                     ; or :none for very large sources
   :selection {:max 1000}
   :export    {:max-rows 100000 :timeout-seconds 60}
   :timeout-seconds 10})

(def telemetry-grid
  (grid/make-grid telemetry
    {:datasource ds
     :dialect    {...}                 ; only for other databases
     :scope      (fn [request] [:= :tenant_id (get-in request [:session :tenant])])
     :cells      {:region {:render (fn [{:keys [value row]}]
                                     [:a.badge {:href (str "/regions/" value)} value])}}}))

(def page
  (grid/make-page
    {:grids         {:telemetry telemetry-grid}   ; grid ID -> grid
     :bthreads      (fn [request] {...})
     :client-events {:shop/order-opened [[:id :int]]}}))
```

The keys that work now are `:label`, `:class`, `:source`, `:row-key`, `:sort`,
`:page-size`, `:page-sizes`, `:count`, `:max-group-depth`, `:group-page-size`,
`:max-open-groups`, `:selection`, `:export` and `:timeout-seconds`, and for a column `:id`, `:label`, `:column`, `:class`, `:format`,
`:sort?`, `:filter`, `:options`, `:max-conditions`, `:group?`, `:aggregates` and `:hidden?`. Each feature brings its own keys, and a key that no feature knows is
an error. All of the options work.

- **The config is plain EDN.** The datasource and functions go in the second
  argument, so a config can live in a file.
- **Everything is off unless allowed.** A column with no `:filter` cannot be
  filtered. Aggregates and grouping work the same way.
- **Column types come from the database.** On start, `make-grid` runs
  `select * from <source> where 1 = 0` and reads its metadata. Preparing it is not
  enough, because DuckDB cannot describe a query before its parameters have types.
  A column that does not exist, or an operator that does not suit its type, fails
  at startup with a message naming the column. A Malli schema checks the config
  itself.
- **The filters that a type can have:**

  | Type | Filters |
  | --- | --- |
  | Whole or decimal number | `:=`, `:not=`, `:>`, `:>=`, `:<`, `:<=`, `:between`, `:in`, `:not-in` |
  | Text | `:contains`, `:not-contains`, `:=`, `:not=`, `:in`, `:not-in` |
  | Date | As for numbers, without `:in` and `:not-in` |
  | Date and time | As for dates, without `:=` and `:not=`. `:=` would find next to nothing |
  | Yes or no | `:=`, `:not=` |
  | Anything else, such as an enum or a UUID | As for text, by its text |

  All of them can have `:empty` and `:not-empty` too. `:in` and `:not-in` need
  `:options`, which are the choices. A column with options has these two, to choose
  several, or `:=` and `:not=`, to choose one.
- **`:hidden? true`** is for a column that shows only when the user asks for it. It is not
  for what a user may not see: the rows in the browser have it anyway.
- **`:datasource` must not be a single connection**, because queries run at the
  same time.
- **`:scope`** adds a condition to every query of a connection, including counts,
  groups and exports. It is where a real project puts tenant or user limits.
- **`:row-key`** makes the sort order total, so rows do not repeat or vanish
  between pages. It may be left out, for a view without a key. Selection is then
  off, and a config that asks for it is an error.
- **`:format`** is a pattern of Java's `DecimalFormat` for a number, or of its
  `DateTimeFormatter` for a date or a time. So it is plain data, and there is no
  pattern language to learn or to write. One that does not suit the column's type is
  an error at startup. Names of months and the like are in English.
- **`:cells`** draws a column's cells. See [Custom cells](#custom-cells).
- **`:client-events`** names the host's own events that a browser may send, with a
  schema for each. An event of the grid or of Pavlov there is an error, because
  `condition-set`, for one, has a part of a query in it.
- **`make-page`** names the grids on a page. The same grid may appear twice, under
  two IDs. A browser can only reach the grids that its page names.
- **`:bthreads`** lets the host app add behavior without editing the grid. For
  example, one that waits on `selection-changed` and updates a detail panel. A
  rule that refuses an action must answer it, not just block it, for the reason
  in [Blocked clicks are replayed](#blocked-clicks-are-replayed).

## Architecture

```text
Browser bprogram, one per page          Server bprogram, one per page
----------------                        -----------------------------------
DOM event -> :data-grid/sort-clicked -> parsed against the schema from config
                                          sorting    -> part-changed :sort
                                          paging     -> part-changed :page
                                          query      -> query-requested
                                                          | subscriber,
                                                          v thread pool
                                                        next.jdbc
                                                          |
                                          rows       <- rows-loaded
DOM ops <------------------------------- rows, sorting, paging, ...
```

### Several grids on a page

A page has one WebSocket and one server bprogram, whatever the number of grids.
Each grid adds its own set of bthreads, named by grid ID and bthread name.

- Every event carries `:grid/id`, and every bthread waits for its own grid:
  `{:wait-where {:data-grid/sort-clicked {:grid/id :orders}}}`. A plain `:wait-on`
  or `:block` would match every grid, so feature code may not use one on a
  `:data-grid/` event. A test checks this.
- Queries run outside the program, so a slow one in one grid does not hold up
  another.
- Selectors start with the grid's own element, `[data-grid-id="orders"]`.

One program, rather than one for each grid, makes links between grids ordinary
bthreads. Neither grid knows of the other:

```clojure
(defn show-lines-of-selected-orders []
  (b/step
   (fn [_state {:keys [type row-keys]}]
     [nil (cond-> {:wait-where {:data-grid/selection-changed {:grid/id :orders}}}
            ;; Our own request, which is done.
            (not= :data-grid/condition-set type)
            (assoc :request
                   #{{:type :data-grid/condition-set
                      :grid/id :order-lines
                      :id :order
                      :value (if (seq row-keys)
                               [:in :order_id (mapv :id row-keys)]
                               :none)}}))])))
```

It also requests `:none` before anything is selected. Otherwise the grid would begin with
the lines of all orders.

The `conditions` feature owns these. The value `:none` shows an empty grid, for when
nothing is selected. Its query has a false condition, which costs the database next
to nothing. Clients may not send `condition-set`.

An empty grid says "No rows", which does not tell the user what to do here. The host's
bthreads can request `empty-text-set` with another `:text`, such as "Select an order to see
its lines", and with nil to go back.

### Modules

A feature owns one piece of state and everything about it: its bthreads, the
client events it accepts, its part of the SQL, and its region of the page.

| Feature | Owns | Listens to other features for |
| --- | --- | --- |
| `sorting` | Sort order | Nothing |
| `filtering` | Filters and their errors | Nothing |
| `conditions` | Conditions set by the host's bthreads | Nothing |
| `grouping` | Group columns and the group in focus | Nothing. `open-groups` tells it which group a click was about |
| `open-groups` | Open groups, and the page of each | A new query, to end what is about the old page. The page shown, to know its groups and open those that were open |
| `paging` | Page and page size | Changes to `:rows` or `:order`, to return to page 1. The total, to know the last page |
| `counting` | Total for the main pager | Changes to `:rows`. The query for the rows, to count with the same parts |
| `columns` | Which columns show, and their order | Nothing |
| `selection` | Selected keys | New rows, on the page or in a group, to mark those selected |
| `copying` | Nothing | All parts, and the selection, to load the selected rows |
| `exporting` | Nothing | The same, and the total, to say if a file does not have all rows |
| `resume` | Restoring a view after a reconnect or from the URL | Any part changing, to tell the browser |

Each feature that a link may set also listens for `view-restored`, to take back its
part. See [The view in the URL](#the-view-in-the-url).

Three core bthreads belong to no feature:

- `query` gathers the parts into one request
- `rows` accepts results and shows them
- `notices` says that the grid is loading, is empty or has failed, and offers to try
  again. It sets `data-state`, which the CSS follows

On the server a feature is a plain map, and a grid is a vector of them:

```clojure
(def feature
  {:id            :sorting
   :config        {:grid [...] :column [...]} ; Malli entries for its config keys
   :check         check              ; config with column types -> what is wrong, or nil
   :client-events client-events      ; config -> {event-type Malli entries}
   :bthreads      make-bthreads      ; grid ID, config -> {name bthread}
   :sql           {:sort add-order}  ; part -> (fn [query value config])
   :heading       heading            ; grid ID, column, label -> Hiccup for the label
   :visible-columns visible-columns  ; config -> IDs of the columns to begin with
   :header-attributes header-attributes ; grid ID, config -> attributes of the header
   :heading-attributes heading-attributes ; column -> attributes of the whole heading
   :header-cell   header-cell        ; grid ID, column -> Hiccup for a row below the labels
   :controls      controls           ; grid ID, config -> Hiccup for the footer
   :toolbar       toolbar            ; the same, for above the headings
   :group-heading group-heading      ; grid ID, address, label -> Hiccup for a group's label
   :group-rows    group-rows         ; grid ID, address -> Hiccup for below a group
   :notice-controls notice-controls ; the same, for where a grid says it has no rows
   :reads         reads              ; config -> [[key column-name]] that it needs of each row
   :all-rows-sql  {:columns pick}    ; as `:sql`, for rows that leave the grid
   :lead-column   lead-column        ; config -> a cell before the columns of each row
   :selection-bar selection-bar      ; what shows when rows are selected
   :selection-controls controls})    ; Hiccup for in there

(make-grid config {:datasource ds
                   :features   (conj grid/default-features my-feature)})
```

This is data to merge, not a framework: bthreads are ordinary `b/scenario` and
`b/step` calls with literal bids. Two features that use the same bthread name,
event type or part are an error at startup.

### Coupling rules

1. **Events are the only contact.** A bthread never reads another's state, and no
   atom is shared between them.
2. **Each fact has one owner.** Only `sorting` requests a `:sort` part. Anyone may
   listen.
3. **Say what happened, not what others should do.** `filtering` announces new
   filters. It does not tell `paging` to go to page 1. That is paging's own rule.
4. **Feature namespaces do not require each other.** They may require only
   `view.cljc` and Pavlov. A test checks this.
5. **Each selector has one owner.** The core draws bare rows and announces
   `page-shown`. Features then mark their own attributes, such as `aria-selected`.
   Headings come with the page, and `sorting` marks its `aria-sort` on them. The header
   is never drawn again, so what the features show there, and what the user types there,
   stays when a column moves.
6. **No IO in feature bthreads.** They request `query-requested`. A subscriber
   does the work, so tests and the model checker can replace it.
7. **Prefer a scenario for each story** over one bthread with many cases. A
   running query and an open group each get their own bthread, spawned when the
   story starts and retired when it ends.

The test of the design: removing a feature from the vector leaves a working grid
without it, and adding search across columns needs one new file and no edits to
the others.

### How features combine into a query

Every feature announces its state in the same form:

```clojure
{:type :data-grid/part-changed :grid/id :telemetry
 :part :filters :value {:region [:= "east"]}
 :affects #{:rows}}
```

`:affects` says what kind of change it is: `:rows` (which rows match, or how they
are grouped), `:order` or `:page`. Others react to the kind, not to a
feature's name. So a new search feature resets the page and the count without
edits to either. Hiding a column affects nothing, so there is not even a query.

A part that a link may have also carries `:params`, its names and texts for the
address, such as `[["filter.region.eq" "east"]]`.

`query` keeps the latest value of each part without knowing what any means. The
SQL compiler applies the `:sql` function for each part to a HoneySQL map, in the
order of the grid's features. It adds the scope last, so that no feature can leave
it out.

One click can change several parts, and each change alone would call for a query.
In this trace from a trial, two grids are linked, the lines grid is on page 3, and
the user selects order 42:

```text
selection-changed  orders
condition-set      lines   order_id = 42
part-changed       lines   :conditions
query-requested    lines   page 3 of order 42     <- wasted, and wrong
part-changed       lines   :page 1
query-requested    lines   page 1 of order 42
```

The first query asks for page 3 of an order that may have one page. `query`
therefore requests at `:priority -10`, below the features, so it runs only when
they have all reacted. The same click then gives:

```text
selection-changed  orders
condition-set      lines   order_id = 42
part-changed       lines   :conditions
part-changed       lines   :page 1
query-requested    lines   page 1 of order 42
```

Every feature must therefore react at the default priority. In the trial, 20 runs
of each version gave two queries without the rule and one with it.

**A passing test does not prove the rule is in place.** In the same trial, changing
a filter on page 7 gave one query even without it, because Pavlov happened to pick
the page change first. It promises no order between requests of equal priority. So
this is checked with the model checker, which tries every order, and not only with
examples.

The rule joins the changes from one event. Separate events, such as typing "ea" and
then "east", can still cause a query each:

- Filter boxes wait for a pause in typing, with `pavlov-input-debounce-ms`, before
  they send anything.
- A newer query cancels the older one. See
  [Results that arrive late](#results-that-arrive-late).

A bthread is also notified when its own request is selected. A step function must
check the event type before it requests again, or it never stops. The trial hit
this too.

### Files

| File | Contents |
| --- | --- |
| `pavlov_data_grid/config.clj` | Config schema, defaults, column types from metadata |
| `pavlov_data_grid/view.cljc` | Pure functions and event constructors shared by features |
| `pavlov_data_grid/core.cljc` | The `query`, `rows` and `notices` bthreads |
| `pavlov_data_grid/features/*` | One file for each feature in the table |
| `pavlov_data_grid/grid.clj` | Merges features and config into a grid |
| `pavlov_data_grid/sql.clj` | Runs the features' SQL functions, and has the dialect map |
| `pavlov_data_grid/db.clj` | Runs, times out and cancels queries |
| `pavlov_data_grid/html.clj` | Chassis markup for the shell, headers and rows |
| `pavlov_data_grid/cells.clj` | What is in a cell: formats and custom cells |
| `pavlov_data_grid/log.clj` | Logs a failure |
| `pavlov_data_grid/export.clj` | Downloads, and the addresses that work once |
| `pavlov_data_grid/text_table.clj` | Rows as text, for a file and for the clipboard |
| `pavlov_data_grid/connection.clj` | One bprogram per WebSocket, so one per page. Knows nothing of grids |
| `pavlov_data_grid/client.cljs` | Starts the browser bprogram and its connection |
| `pavlov_data_grid/client/` | One file for each browser bthread. Also `drag_events.cljs`, which tells `drag-column` what the pointer does, `connection_events.cljs`, which has the clock and the focus for `connection-status`, `copy_events.cljs`, which has the clipboard for `copy-rows`, and `translate_click.cljc`, which adds the Shift key |
| `pavlov_data_grid/client_events.clj` | Parses what browsers send, with the schemas of the features |
| `pavlov_data_grid_demo/` | Server, config, demo data, page |
| `resources/pavlov_data_grid_public/css/data-grid.css` | Structure and themes |

Bthreads are `.cljc` so that browser and server bthreads can be put together in
one program on the JVM and model checked. `filtering.clj` and `grouping.clj` are the
exceptions, because they read dates and numbers with Java, and run only on the server. The rows' HTML is made by a function
passed to the core. Features return their controls as Hiccup, which is only data,
and change them with DOM ops. So neither depends on Chassis.

### Browser bthreads

| Bthread | Why it cannot be on the server |
| --- | --- |
| `resize-column` | Must follow the pointer. Keeps the widths, which the server has no use for |
| `drag-column` | Must follow the pointer. Sends the column and its place once, on drop |
| `active-cell` | Arrow keys must move focus at once, and focus must survive a new page |
| `connection-status` | The server cannot report its own absence. See [Without a connection](#without-a-connection) |
| `copy-rows` | Only the browser has the clipboard. See [Copying](#copying) |
| `copy-status` | Says what was copied, for four seconds. For a cell, the server knows nothing of it |
| `forward-events` | Sends the grid's events to the server, once each |
| `resume` | Begins each connection with the last view the server confirmed |
| `address` | Only the browser has the address bar. Keeps the confirmed view there |

They follow the same coupling rules. Everything else is
forwarded to the server.

`forward-events` has no list of events, which each new feature would have to
extend. The markup holds the event instead, as the server wrote it:

```html
<button pavlov-on-click=":data-grid.client/message"
        pavlov-send="{:type :data-grid/page-requested :grid/id :orders :value 2}">
```

The browser sends that text as it is, with what is in the element if it is an
input, and whether the Shift key was down. The server reads it and checks it
against the feature's schema, like anything else from a browser.

### Events

- Client to server: `retry-requested`, `sort-clicked`, `filter-changed`,
  `filter-added`, `filter-removed`, `filters-cleared`, `grouping-added`,
  `grouping-removed`, `group-opened`, `group-closed`, `group-focused`, `focus-left`,
  `page-requested`,
  `page-size-changed`,
  `column-moved`, `column-shifted`, `column-hidden`, `column-shown`, `row-toggled`,
  `page-selection-toggled`, `selection-cleared`, `copy-requested`, `export-clicked`,
  `resume-requested`.
- Inside the server: `part-changed`, `condition-set`, `query-requested`,
  `rows-loaded`, `count-loaded`, `query-failed`, `page-failed`, `total-changed`,
  `focus-requested`,
  `view-restored`, `page-shown`, `group-shown`, `selection-changed`, `selection-refused`,
  `export-requested`, `export-ready`.
- Server to client, besides DOM ops: `view-confirmed`, `copy-answered`.
- Inside the browser, among others: `address-opened`, `address-changed`.

All of the server's carry `:grid/id`. They are in the `:data-grid/`
namespace, or in `:data-grid.client/` if they happen in the browser.

Rows, counts, the rows of a group and those to copy are all loaded with
`query-requested`, which names its `:purpose`. The browser begins each connection with `resume-requested`,
which `resume` passes on as `view-restored`, and each feature takes back its own part.
Those announcements have an empty `:affects`, so that restoring the filters does not
lose the page. The rows and the count are requested again anyway.

`selection-changed` contains the row keys as database values. It is the hook for
the host app.

## The view in the URL

The view is kept in the URL's fragment, as names and texts that a person can read:

```text
/orders#orders.filter.total.gt=100&orders.page=3&orders.sort=total.desc&order-lines.size=100
```

- **A fragment, not a query string**, because browsers do not send fragments to
  the server. Filter values then stay out of server logs. They are still in the
  browser's history and in any link a user shares.
- It holds sort, filters, page, page size, grouping and focus, and the columns that show,
  in their order. It leaves out selection, open groups, widths and conditions set
  by the host.
- What a grid shows by default is not in it.
- The server sends `view-confirmed` after each change. The `address` bthread requests
  the new address, and a subscriber calls `history.replaceState`. Back therefore
  leaves the page, and does not undo filters one at a time.
- On load, `resume` sends the fragment as `resume-requested`, the same event as
  after a reconnect. The grid makes one query, not one for the default view and
  one for the restored view: on the server, `resume` blocks the grid's queries until
  the view is there. This is safe, unlike blocking clicks, because the grid itself
  requests its queries, with the latest parts each time.
- Opening another link to the same page changes the view, and does not load the
  page again.
- A link is client input. Each feature checks its own names and texts. What is no
  longer valid, such as a filter on a removed column, is left out, and the rest
  still applies. A page past the end becomes the last one.
- `:address? false` turns this off for a page that uses the fragment for its own
  routes. The view then still lasts through a lost connection.

## Custom cells

```clojure
:cells {:status {:render (fn [{:keys [value text row]}]
                           [:span {:class ["badge" (str "badge--" text)]} text])
                 :needs  #{:severity}}}
```

- The function gets the database value and its text, and returns Hiccup. It is passed
  to `make-grid`, so the config stays plain data.
- `row` has the shown columns, by their IDs, and those in `:needs`. `:needs` can name
  a column's ID or any other column of the source, so a cell can use what the grid
  does not show. The query reads these too.
- Chassis escapes text and attributes. Two things stay with the host, and the README
  will warn of them:
  - It does not check that a link is safe, so a database value must not be a whole
    `:href`.
  - A project can teach next.jdbc to turn JSON into maps. Hiccup takes a map for
    attributes, so `[:span value]` is then not safe. `text` is always a string.
- It runs on the server for each cell shown, so it must not do IO.
- If it throws, the cell shows the plain text and the error is logged.
- A cell can send an event of the host's own. `grid/send-on` makes the attributes, and
  the host names the event in `make-page`:

  ```clojure
  [:button (grid/send-on :click {:type :shop/order-opened :id (:id row)}) "Open"]
  ```

  Such an event carries what it needs, so it means the same after the page of rows
  has gone. A user can send any value that the schema allows, so the host's bthread
  must still decide whether they may.
- CSV export will use the plain value.

## Problems the design must handle

### Blocked clicks are replayed

Blocking user events while a query runs, or while offline, looks like the natural
use of Pavlov. It is wrong here: a blocked external event is kept, and is selected
once the block ends. We tested this. Clicks made during an outage would all fire
on reconnect.

- While loading, nothing is blocked. A new intent replaces the running query.
- While offline, the grid is `inert`, so no events arise. It must not use
  a bthread like the `make-forward-events-bthread` of `examples/web`, which
  keeps events while offline. The grid's own `forward-events` sends each event
  once, and drops it if there is no connection.

### Without a connection

The page reconnects by itself, and `resume` brings the views back. Until then:

- The controls and rows of all grids are `inert` at once, also before the first
  connection. The message is not, or a screen reader could not read it. Neither is the
  table around the rows, so the user can still scroll it.
- The message and the dimming wait half a second. A page usually reconnects sooner, and
  then only the rows load again. The clock is in `connection-events`, and tells the
  bthread with an event.
- `inert` takes the focus away. `connection-events` keeps the element that had it, and
  gives it back, unless the user has gone elsewhere. If new rows then replace a cell,
  `active-cell` takes over, as for any new page.
- Each connection begins with the last view that the server confirmed. Text typed just
  before the drop, which had not become the view yet, is gone from its box as well. So
  the box and the rows agree.
- A lost network does not close the socket. The browser's `offline` event closes it at
  once. If the browser does not notice, for example when the server's machine is gone,
  the heartbeat does after 20 to 40 seconds. Clicks do nothing in that time.
- The waits between attempts go up to 10 seconds, so a grid can take that long to come
  back after a long outage.

### Results that arrive late

Each query has a `:request/id`, unique for its grid and `:purpose`. `rows` spawns a
scenario for each query, which waits for an answer with the same three, and is
retired by the next query. An older result matches nothing and is dropped. A group's
query also has the group's address, and ends with the group. The
older statement is also cancelled, so quick typing in a filter does not pile up
work on the database. When the browser disconnects, its queries are cancelled.

**A cancel can come too early.** PostgreSQL ignores one that arrives before it has
begun on the query. Its driver then takes the query for cancelled, and never tries
again, not even when the timeout is up. In a trial, most cancels within 5 ms of the
start were lost, and the queries ran on past their timeout. None of 8 were lost
after 50 ms. So a statement gets 250 ms before it is cancelled. That is a margin and
not a guarantee, so the README will advise a `statement_timeout` in the database.

### Clicks on a page that has gone

This matters because rows and groups can be clicked. A click can
cross with a new page on the wire. Each rendered page has a number, the
`:request/id` of its query, and rows and groups are addressed as page number plus
position. The server keeps the real keys for the current page, and ignores other
page numbers. So keys of any type or width never go through the browser.

### Safety

- Squint has no keywords, so an event that the browser makes itself has strings for
  its type and IDs. The parser turns them back into keywords only where the schema
  has one, and drops any key or event that it does not name.
- Identifiers come from the config, looked up by column ID. An unknown ID is
  rejected by the event schema, and left out of a link. So none reaches the SQL
  compiler.
- Values are parsed to the column's type and sent as parameters. Bad input shows
  an error on that filter and runs no query. The rows, and the link, keep the
  last filter that was right.
- `%` and `_` in a "contains" filter are escaped.
- Chassis escapes cell contents and labels. A test has markup in data.
- Database error messages are logged. The browser gets a general one.
- The WebSocket checks the origin, in the demo's middleware. Authentication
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
- **PostgreSQL's driver calls an enum a text**, but the database refuses to compare
  the two. So only the types that are known to be texts count as such. Any other is
  cast to a text for a filter, which cannot use an ordinary index.
- **The order of texts is the database's own**, so letters can sort differently on
  the two.
- **A time with a time zone** is compared by the rules of the database's session. No
  test covers this yet.
- **Column metadata needs no rows.** A query with a false condition gives it on
  both.
- **Aggregates need aliases**, because the default names differ.

Source queries are wrapped as `select ... from (<source>) as src`, so a query, a
table and a view take the same path.

### Other databases

next.jdbc connects to many databases, but SQL differs between them: quoting,
`nulls last`, `ilike`, and the text type used in casts. These are in one small
dialect map, `default-dialect` in `sql.clj`, and a project can pass its own. **We
will claim support only for DuckDB and PostgreSQL**, which the tests run. MySQL and
SQLite should need a dialect entry. SQL Server and Oracle also need different paging.

## Several filters on a column

A column can ask for "below 10 or above 100", and can leave values out.

**Leaving out, and "is empty".** Like the others, a column has these operators only if
its `:filter` names them.

| Operator | Meaning | Types |
| --- | --- | --- |
| `:not=` | Is not | Those that have `:=` |
| `:not-contains` | Does not contain | Those that have `:contains` |
| `:not-in` | Is none of the chosen | Columns with `:options` |
| `:empty`, `:not-empty` | Has no value, or has one | All |

- **Rows without a value stay in the first three.** SQL's own `<>` would drop them, and
  a user who hides "east" does not expect to lose rows without a region.
- `:empty` means null. An empty text counts as a value, as it does in a sort.
- `:empty` and `:not-empty` need no text, so the text box is hidden, and they apply at
  once. A column that has only these starts with "Any".

**Several conditions.** `:max-conditions 2` on a column allows that many. It is 1 by
default.

```clojure
{:id :latency :filter #{:between :> :<} :max-conditions 2}
```

- A small "+" by the filter opens another row of controls below it, and each added row
  can be removed. With two or more, a switch says whether a row must match "all" or
  "any" of them. Columns are still joined by "and".
- It is one switch for the column. "a and b or c" would need brackets.
- A condition with nothing entered is left out, and one with a mistake keeps its last
  right value.
- The page has all allowed rows of controls from the start, and hides those not in use.
  Showing one then replaces no input that a user is typing in. Each keeps its number, so
  closing one moves none of the others.
- Opening one moves the focus to it, and closing one moves it to the "+".
- **Events:** `filter-added`, `filter-removed`, and `filter-changed` with a `:condition`,
  which is the first if it is left out. The `:value` of the `:filters` part is
  `{:latency [:< 10]}` for one condition, and `{:latency [:any [:< 10] [:> 100]]}` for
  several. A host that listens to it must know both.
- **SQL:** the "or" of a column is in brackets, so it cannot weaken the filters of other
  columns, the host's conditions or `:scope`. A test checks this.
- **Links:** the first condition keeps the form it has, so old links still work. Later
  ones have a number, because a view is sorted by name and would lose their order:

  ```text
  filter.latency.2.gt=100&filter.latency.lt=10&filter.latency.match=any
  ```

- All of it is within `filtering`. No other feature had to change.

## Grouping

What the user can do, with the phase in which it comes:

- **4a. Choose up to `:max-group-depth` columns** from the menu of the group bar, which
  is above the headings. Each has a chip there that removes it.
- **4c. Drag a heading to the bar** to group by it, at the place where it is dropped.
  Drag a chip to change the order. See [Dragging](#dragging).
- **4a. The page then lists the groups of the first column**, each with its count and
  aggregates. Paging counts these top-level groups.
- **4a. Open a group** to load one page of the next level, or of its rows, below it.
  Closed groups cost nothing. Several can be open at once.
- **4b. Page within a group.** Each open group has its own pager, such as
  "1–50 of 3,200,000 rows". Another page replaces the rows shown, and does not add to
  them. The total is the group's own count, so it needs no query. How many groups are in
  a group is unknown, so there it says "Groups 51–100".
- **4b. Focus** makes a group the whole grid. Its value becomes a condition, that level
  of grouping goes away, and the main pager takes over. A breadcrumb leads back. This is
  the way to work through a large group. The inline pager is for a quick look.
- **4b. At most `:max-open-groups` groups are open**, 10 by default. Opening another
  closes the oldest. The page therefore has a fixed limit on rows, whatever the size of
  the groups.
- **4b. Groups stay open** when the rows are sorted or filtered, if they are still on the
  page. Each open group is then a query, which is why there is a limit.

### Dragging

- The browser bthread `drag-column` runs the drag, because it must follow the pointer.
  It begins after a few pixels, so a click still sorts, or removes a chip. Escape ends it.
- It knows nothing about grouping. The markup says what can be dragged, with
  `pavlov-drag` and `pavlov-drag-label`, and where to: `pavlov-accepts` lists the columns
  that a place takes, and its `pavlov-send` is the event for a drop. The browser adds the
  `:column`, and the column that it comes `:before`, if there is one. The header takes
  headings in the same way, to reorder the columns.
- The server keeps `pavlov-accepts` up to date. It leaves out a column that is in the
  focus, and new ones when there is no room for more. The bar lights up only for what it
  takes, and a heading cannot go to another grid.
- A drop is one event, `grouping-placed`, for a new column and for one that moves.
- It uses pointer events. The browser's own drag and drop does not work well for buttons
  in Firefox, and headings and chips are buttons.
- It is for a mouse or a pen. On a touch screen a drag scrolls, so there, and for the
  keyboard, the menu and the chips do the same: they add at the end, and remove.

### Config

- `:group? true` lets users group by a column. `:aggregates` is a vector of `:sum`,
  `:avg`, `:min` and `:max` for a column of numbers, or of `:min` and `:max` for a date
  or a time. They show in that order.
- The database computes them over the whole group, not over the rows shown.
- They have the column's `:format`. Without one, an average or a sum has at most two
  decimals.

### Rules

- **No value is a group of its own**, "No value", and is matched with `is null`.
- **A column of another type**, such as an enum, is grouped by its text, as it is
  filtered.
- **Order.** Groups follow the grid's order as far as it is about them. Sorting by the
  group's own column sorts them by value. Sorting by a column with aggregates sorts them
  by the first one, so "largest average first" is one click on a heading. An order by any
  other column only applies to the rows inside. Ties, and groups without an order, go by
  value.
- **A group's label is the plain text of its value**, and not a custom cell, which could
  have a button within the button that opens the group.
- **The count** of the grid is then of groups: "6 groups".
- **Links** have the columns to group by and the focus, as
  `group=region&group=status&focus.region=east`, but not which groups are open. No value
  is `focus.region.empty=`. A value of over 200 characters is left out, as a link might
  not fit it.
- **A group that was open** begins at its first page again when the rows change. One that
  is not on the new page is forgotten, and does not open if it comes back.
- **When there are too many**, the oldest that has no open group in it closes. So the one
  just opened, and those around it, never do. `:max-open-groups` must therefore be at
  least the depth of the groups, or it is an error at startup.
- **Leaving a focus** leads to the first page of the groups, with all of them closed.
- **Removing a column** that is in the focus also leaves the focus.

### Modules

`grouping` owns the columns to group by and the focus, and `open-groups` the groups that
are open.

- The part `:grouping` has the `:columns` that are still to group by, such as `[:status]`,
  and the `:focus`, a path such as `[[:region "east"]]`. Its SQL function adds the values
  of the focus as conditions, and turns the query for rows into one for the groups of the
  first column. It is one part, because a focus always changes both.
- A group's own query has the parts of the page around it, with the rest of the columns
  to group by, and a part `:group` with its values as conditions and its page. So
  nothing needs to know how deep it is, and what filters the page also filters the group.
- **An address** says which group a click is about: the number of the page's query, and
  then a position for each level, such as `[5 2 0]`. A click on a page that has gone
  matches nothing. Values never go to the browser and back.
- **A path** says which group it is in the data, whatever page it is on. The groups to open
  again are kept as paths.
- **A focus** starts with a click on an address. The bthread of that list knows its path,
  and requests `focus-requested` with it, which `grouping` waits for. A host's bthread can
  request it too.
- **A bthread for each page of an open group** asks for its rows and shows them. It ends when the
  group, or one around it, is closed or opened again, and when the page has a new query.
  So a late answer finds nobody waiting. `db.clj` cancels its query at the same moments.
- **Another page of a group** is the same event as opening it, with a `:page`, and so is
  the "Try again" of a group that failed. So one rule says what ends the old page. The
  groups on each page of a group have positions of their own, so a late click cannot open
  the wrong one. A failed group leaves the rest of the grid as it is.
- `group-opened` and `group-closed` are two events, and not one that toggles, so that a
  click means the same whatever happened meanwhile.

- What is drawn in a group is model checked: only the answer to its last query, and only
  while it and those around it are open. The first version of that check passed even with
  the rules broken, because it looked for a text that was always there. Breaking the
  rules on purpose showed it.

### Large groups

With millions of rows in a group, the browser and server do no extra work, but the
database does:

- The first pages of a group are fast with an index on the group column and the sort
  column. Without one, the database scans and sorts to find them.
- Deep pages in a group are as slow as deep pages elsewhere.
- Aggregates read every matching row. For very large tables, use a view with the totals
  ready, or leave the aggregates out of the config.

## Columns

What the user can do:

- **Move** a column by dragging its heading along the header, or with "Move left" and "Move
  right" in the menu of the heading. The menu stays open, to go several places at once.
- **Hide** it from that menu. The "Columns" button below the grid lists all columns with
  checkboxes, and says "5 of 6" when some are hidden. The last one cannot be hidden.
- **Resize** it by dragging the edge of its heading. A double click brings back the automatic
  width. The menu has "Wider", "Narrower" and "Automatic width". Escape ends a drag.

The menus are for the keyboard and for touch, where a drag scrolls. They work for a mouse too.

### How it works

- **Every row has the cells of all columns, in the order of the config.** Each grid has a
  small style sheet of its own, which says where each column goes, or that it does not show.
  `view/columns-style` writes it. A change replaces that one text. So it needs no query, open
  groups stay open on their page, and a filter keeps what the user types.
- The price is that hidden columns are read and sent as well. That is little for a page of
  rows. For a very large column, leave it out of the config.
- **The order of the markup is not the order on the screen.** The arrow keys go by the
  screen everywhere. The Tab key goes through the row of filters, and there Chrome is told to
  follow the screen (`reading-flow`). Other browsers may follow the config's order.
  `aria-colindex` is the
  place in the config, for headings and cells alike.
- **A group's label** has the room up to the first column with aggregates. If that is the
  first column itself, its aggregates are beside the label. Both places have them, and the
  style sheet shows one.
- **A hidden column still filters and sorts** if it did before.
- A column that is shown again goes back to where it was. After a link, it goes after the one
  that it follows in the config.
- A link has the visible columns in their order, as `columns=node.region.latency`. It has none
  if they are the config's.
- **Widths are only in the browser**, in the bthread `resize-column`. They last through a lost
  connection, but not when the page is loaded again. Columns share the room until the user
  resizes one. That one and those to its left then have fixed widths, because its edge would
  otherwise not stay under the pointer. Those to its right share what is left.
- While dragging, the grid does not scroll sideways by itself. The menu does what is then out
  of reach.

## Look and theming

- A theme is a set of variables, and nothing else. All rules read them, so a new theme
  needs no selectors:

  ```css
  [data-theme="mine"] {
    --dg-color-scheme: light;
    --dg-bg: #fffdf7;
    --dg-accent: #7a3cff;
    --dg-glow: 0%;
    ...
  }
  ```

- `data-theme` can be on the page, on the grid, or on anything between them. The
  nearest one counts, because the variables are inherited. A page that switches
  between light and dark needs one attribute on `html`.
- To change a part of a theme, a host sets some of the variables on `.data-grid`. Soft
  and glowing shades are made from the accent on the grid itself, so they follow it.
- Themes and structure are in cascade layers, so a host's own CSS wins without
  `!important`. A browser test checks this.
- **Cyber** is the default: near-black panels, an edge that goes from cyan to magenta,
  brackets on two corners, glowing headings for sorted columns, and rows that fade in.
  While a query runs, a light runs along the header and another sweeps down the
  grid. Both wait 150 ms, so that a quick query does not flash. It uses the palette of
  the pages in `examples/web`. So does the glow of the active cell.
- **Paper** is a plain light theme. It proves that theming works, and is a sensible
  start for a business app. It has no glow, corners or sweep.
- The text colors of both have a contrast of at least 4.5 to 1 with the backgrounds of
  the rows and the header. We worked this out, and no test checks it.
- **Without rows**, the grid says so in its middle: with "Clear filters" if there are
  any, or with "Try again" after a failure. The old rows then stay behind it, very
  faint. Before the first rows, lines keep their place, so the page does not jump.
- `:class` on the grid and on columns is added to the generated classes. Columns of
  numbers get `is-number` by themselves. State is in attributes, such as `aria-sort`,
  `data-state` and later `aria-selected`, so CSS can use it.
- An empty cell shows a dash. It is made by CSS, so it is not in what a user copies.
- Column widths are CSS variables on the grid's frame, so a resize is one DOM op, not one
  per cell.
- `prefers-reduced-motion` turns the moving lights and all transitions off. The
  header's line then stays lit while a query runs.
- The list of a pick-several filter is a popover, placed with CSS anchor
  positioning. A browser without that shows it in the middle of the window. We tried
  this in Chrome with those properties taken out of the stylesheet, and not in such a
  browser.
- Fonts fall back to system ones. The grid loads nothing from other sites.

## Accessibility and keys

`role="grid"`, or `treegrid` if it can have groups, with `aria-rowcount`, `aria-rowindex`,
`aria-colcount`, `aria-colindex` and `aria-sort`. The rows of the headings count too. Groups,
and the rows in them, have no number, and the count is then -1, for unknown.

| Key | Action |
| --- | --- |
| Arrows | Move the active cell |
| Home, End | First or last cell of the row. With Control, of the grid |
| Page Up, Page Down | Previous or next page, of the innermost open group that has several, or else of the grid |
| Enter on a heading | Sort. With Shift, sort by several columns |
| Enter on a group's row | Open or close it, from any of its cells |
| Enter on a filter | Go into it |
| Tab | The other controls of the cell, such as the menu of a heading, or of the row of filters. Then out of the grid |
| Escape | Back to the cell |
| Space on a row | Select it, from any cell without a control of its own. With Shift, as far as the last one |
| Control and C | Copy the selected rows, or the cell if there are none |

- **The rows and headings are one tab stop**: the active cell. The controls in all other
  cells have a `tabindex` of -1, also those that the host draws. The bar for groups and the
  footer have ordinary controls.
- **The focus is on a cell, or on its first control if that is a button, a link or a
  checkbox.** So
  Enter and Space do what they do on any button, and a screen reader reads it as one.
- **A field keeps its keys.** Arrows and the rest move the active cell from everywhere but a
  text field or a list.
- **The active cell stays when rows are replaced**: at the same place in its list of rows, or
  at the first row after Page Up or Page Down. If its group closes, it goes to the group's
  row, and if there are no rows, to the headings. The focus goes with it only if it was there.
- **A group's row has fewer cells.** The bthread remembers the column that the user came
  from, for the next row that has it.
- A button names its key in `aria-keyshortcuts`, and the browser sends what the button would.
  So `active-cell` knows nothing of paging. `pavlov-enter` marks where Enter leads.
- `active-cell` decides where to go. `active-cell-events` reads the page, finds out when a
  cell is gone with a `MutationObserver`, and moves the focus.

A menu on each heading moves, resizes and hides its column, because a drag cannot be done
from a keyboard.

## Selection

- Each row begins with a checkbox, in a cell that is not a column: it cannot be moved,
  hidden, sorted or exported. The one in the headings is for all rows in view, also those
  in open groups.
- **The browser names a row by its place**, such as `[5 2 0]`, and the server has the key.
  So a key can be of any type, and a browser can only select what it was shown.
- **The selection lasts** through other pages, sorts, filters and groups. A bar in the grid
  shows how many rows there are, whether in view or not, so nothing is copied unseen.
- With Shift, all rows from the last one clicked become what that one is.
- More than `:max` are refused as a whole, and the bar says why. The keys are in the memory
  of the server, and in the query that loads them again.
- There is no way to select all rows of a large result. Exporting them needs none.
- **A new connection starts without a selection**, because the browser does not have the
  keys. The page then shows none.

`selection-changed` drives other grids, as in
[Several grids on a page](#several-grids-on-a-page).

## Copying

1. `copy-rows` in the browser starts to write to the clipboard at once, with a text that is
   still to come, because browsers allow it only just after a click or a key.
2. The server loads the selected rows again by their keys, in the order of the grid and
   with its visible columns, whatever the filters are now.
3. The text has tabs between the cells, and no headings, so that it can go below rows that
   are in a spreadsheet already. An export has headings.

- Without a selection, Control and C copy the cell as it shows. That needs no server.
- A field, and a text that the user has marked, copy as they do anywhere.
- Browsers have the clipboard only on pages with HTTPS, or on `localhost`. Elsewhere this
  uses the old `execCommand`.

## CSV export

1. `export-clicked` makes the server store the current view, and the scope of that browser,
   under a random token, which works once and expires after a minute.
2. The browser downloads `/export/:token` as an ordinary GET. The host mounts
   `export-handler` there, behind the same authentication as the page.
3. The server streams rows as it reads them, up to `:max-rows`.

- It has all matching rows, not just the page, or only the selected ones, with the visible
  columns in their order. Grouped views export the underlying rows, in the order of the
  sort.
- **If the file does not have all rows, the grid says so**, with both numbers.
- Values are plain, `1234.5` and not `1,234.50`, so that a spreadsheet can calculate.
- Text starting with `=`, `+`, `-` or `@` is prefixed with a quote, so that a spreadsheet
  does not run it as a formula. This is so for the clipboard too.
- The file begins with a byte order mark. Without it, Excel does not read it as UTF-8.
- PostgreSQL streams only with autocommit off and a fetch size set. A test has slow rows,
  and checks that the first arrive long before the last. DuckDB works out the whole result
  first, in its own memory.
- **An error halfway must not end the file as if it were whole.** The response is then not
  closed but broken off, so the browser reports a failed download.
- Tokens are in the memory of one process. With several servers, the download must reach
  the one that has the WebSocket.

## Changes outside the grid

These are made. `devenv up` as a whole has not been run yet.

| Where | Change |
| --- | --- |
| `devenv.nix` | Add the DuckDB command line, and build the browser code in `devenv up` |
| `dev/dev.clj` | Start the demo on port 5081 |
| Root `deps.edn` | Add the app. Add `pavlov-devtools` to `:test`, for model checks, and PostgreSQL's driver |
| CI | Add a PostgreSQL service to the JVM job |

The published library should need no changes.

**DuckDB in the devenv shell needs no workaround.** Its native library needs
`libstdc++.so.6`, which the shell does not provide, but Nix's own JVM has already
loaded it. The DuckDB command line in nixpkgs is version 1.5.5, older than the
2.0.1 driver.

**Queries run on ordinary threads, not Pavlov's virtual ones.** A driver written in
C, such as DuckDB's, holds the thread under a virtual one for the whole query.
There are only about as many of those as processors, so a few slow queries would
hold up every other virtual thread.

## Demo

`/` shows 1,000,000 rows of made-up network telemetry, produced by one
DuckDB `create table` statement. That took about a quarter of a second in our
test. Each server process gets its own temporary file, because DuckDB lets only one
process write to a file, and the browser tests run beside the dev server. A second
grid shows only the critical nodes, from a query with a parameter, and begins with
the slowest.

It draws its own cells: a badge for the status, a bar for the latency, whose color is
from the status even in the grid that does not show it, and a button for the region.
That sends an event of the demo, and a bthread of the demo then limits the second grid
to the region with `condition-set`. The switch between the two themes is another such
event. The choice of theme is not kept when the page is loaded again.

`/orders` has two linked grids in the Paper theme: selecting orders shows their lines. The
100,000 orders come from a query with a join, and have a badge for the status. The lines
come from a view of the database, and their key has two columns. Prices are decimals. It
shows that nothing depends on the telemetry table: it needed one addition to the grid,
`empty-text-set`.

The link is three bthreads of the demo, in `orders.clj`: one sets the condition, one the
text of the empty grid, and one says beside the heading whose lines they are. That is also
a button to clear the selection, with an event that the grid has anyway.

Each page has its own WebSocket and downloads, at its own addresses. Both use the same
bundle, which finds the address of the WebSocket in the page. What the pages share is in
`layout.clj`.

## Tests

- **SQL:** each view state gives the expected rows on DuckDB. The same tests run
  on PostgreSQL when `PG_TEST_URL` is set, as it is in CI.
- **Features alone:** each feature runs in a program with no other, driven by
  events. A feature that cannot be tested this way is too coupled. So far
  `conditions` is tested only in a whole grid.
- **Any combination:** the grid works with each feature left out in turn.
- **Groups:** for columns of every type, and up to three levels, each row is in its
  group, as worked out without a database. For each group of every type, a focus and the
  link to it show the same rows. All pages of a group together have each row once.
- **Generated views:** for random valid view states, walking through the pages
  returns every matching row exactly once, in the order worked out without a
  database. The views are given as links, so this also tests those.
- **Bad clients:** unknown columns, forbidden operators, wrong types, SQL in
  values, and old page numbers.
- **Several grids:** two copies of one grid on a page do not affect each other.
- **URL:** a view survives being written to a URL and read back. Links with
  invalid parts open without them.
- **Model checks:** the core and its features with a database that can delay,
  reorder and fail. These exist:
  - rows from an old request are never shown after a newer request
  - the grid never stays in a loading state
  - a click that changes several parts causes one query
  - the first query is for the whole of a restored view
  - the browser is told only of whole views
  - what is drawn in a group is the answer to its last query, and the group is open
  - no more than `:max-open-groups` groups are open

  Still to come, with the browser and server bthreads together and a network that can
  delay and fail:
  - after a reconnect, the grid shows the last confirmed view. A browser test covers
    the plain case
- **Cells:** formats on each database, cells that need other columns, that fail and that
  have markup in them. The host's own events, and those that it may not name.
- **Browser:** the main paths in Chrome, with the Squint bundle.

## Phases

Each ends with something that runs, with all suites passing.

- [x] **0. Setup.** DuckDB loads in devenv and CI. Demo data. A page with two
      grids, each listing 50 rows, over one WebSocket.
- [x] **1. Config and paging.** Config checks, column types, SQL compiler, count,
      page controls, cancelling, timeouts, errors. PostgreSQL in CI. The feature
      map, with `paging` and `counting` as the first features. The first events from
      the browser, so also `forward-events` and their parser. The coupling test gains
      the rule that features do not require each other.
- [x] **2. Sorting and filtering.** Including sorting by several columns, and the
      dialect map. The view in the URL, with `resume`. The `conditions` feature, and
      the `:bthreads` of `make-page` that use it.
- [x] **3. Look.** Cyber and Paper themes, in a layer of their own. Empty and error
      states. A class for the grid. A fallback for the list filter. Custom cells, with
      `:needs` and the host's own events, and `:format` for plain ones.
- [x] **3b. Several filters on a column.** The operators that leave rows out, "is empty",
      and several conditions joined by "and" or "or". The random views of the tests
      have them too, on both databases.
- [x] **4a. Groups.** The group bar with a menu, counts, aggregates, and opening and
      closing groups inside each other. An open group shows its first page.
- [x] **4b. Large groups.** A pager for each open group, the limit on open groups,
      groups that stay open when the rows are sorted, and focus.
- [x] **4c. Dragging** a heading to the group bar, and a chip to another place in it.
- [x] **5a. Columns.** Resize by dragging the edge of a heading. Reorder by dragging a
      heading along the header, with the drag of 4c. Hide columns, and show them again.
      A menu on each heading does all of these too, for the keyboard and for touch.
      Links keep the order and what is hidden, but not the widths, which depend on the
      screen.
- [x] **5b. Keyboard.** The active cell, and the [keys](#accessibility-and-keys) that
      move it, sort, and open and close groups. The focus survives a new page of rows.
- [x] **5c. Connection.** The grid says when it is offline or reconnecting, and is
      `inert` until it is connected again. The focus is then where it was.
- [x] **6. Selection, copying and export.** A checkbox for each row, and the keys. Copying
      the selected rows or a cell. CSV of all rows or of the selected ones. A test links two
      grids by their selection.
- [x] **7a. Orders demo.** Two grids linked by their selection, on a page of their own.
- [ ] **7b. Model checks in full.** The browser's and the server's bthreads together, over a
      network that can delay and fail.
- [ ] **7c. README** on using the grid in another project.

The model for late results, for several parts changing at once, and for a grid that
never stops loading was written in phase 1, and the one for restoring a view in
phase 2. Each was seen to fail when its main rules were broken on purpose.

## Later

Editing cells, live updates when data changes, keyset paging, endless scrolling,
search across columns, filter lists read from the data, pivoting, saved views,
pinned columns, pasting (with editing), selecting ranges of cells.
