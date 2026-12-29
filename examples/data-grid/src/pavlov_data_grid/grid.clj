(ns pavlov-data-grid.grid
  "Make grids from configs, and pages from grids. See PLAN.md."
  (:require [pavlov-data-grid.cells :as cells]
            [pavlov-data-grid.client-events :as client-events]
            [pavlov-data-grid.config :as config]
            [pavlov-data-grid.connection :as connection]
            [pavlov-data-grid.core :as core]
            [pavlov-data-grid.db :as db]
            [pavlov-data-grid.export :as export]
            [pavlov-data-grid.features.columns :as columns]
            [pavlov-data-grid.features.conditions :as conditions]
            [pavlov-data-grid.features.copying :as copying]
            [pavlov-data-grid.features.counting :as counting]
            [pavlov-data-grid.features.exporting :as exporting]
            [pavlov-data-grid.features.filtering :as filtering]
            [pavlov-data-grid.features.grouping :as grouping]
            [pavlov-data-grid.features.open-groups :as open-groups]
            [pavlov-data-grid.features.paging :as paging]
            [pavlov-data-grid.features.resume :as resume]
            [pavlov-data-grid.features.selection :as selection]
            [pavlov-data-grid.features.sorting :as sorting]
            [pavlov-data-grid.html :as html]
            [pavlov-data-grid.sql :as sql]
            [pavlov-data-grid.text-table :as text-table]
            [pavlov-data-grid.view :as view]))

(def default-features
  "Each changes the query after those before it. So `grouping` comes after the features
  that filter and sort, and `open-groups` is last."
  [resume/feature
   conditions/feature
   sorting/feature
   filtering/feature
   counting/feature
   paging/feature
   columns/feature
   selection/feature
   copying/feature
   exporting/feature
   grouping/feature
   open-groups/feature])

(defn- grid-client-events
  "The events that a browser may send to a grid."
  [{:keys [config features]}]
  (into (core/client-events config)
        (map (fn [{:keys [client-events]}]
               (when client-events (client-events config))))
        features))

(defn- make-bthreads
  "The bthreads of one grid, with the grid's ID in their names. Features find
  more in the config that they get: `:rows->html` draws rows, `:group-label` takes a
  column's ID and a value, and returns the text of its group, `:rows->text` takes column
  IDs and rows and returns text for the clipboard, and `:header-row-count` is the number of
  rows above those of the page."
  [grid-id {:keys [config features] :as grid}]
  (let [rows->html (html/make-rows->html grid-id grid)
        config (assoc config
                      :rows->html rows->html
                      :rows->text text-table/rows->text
                      :header-row-count (html/header-row-count grid-id grid)
                      :group-label (cells/make-group-label config))]
    (into {}
          (for [bthreads (cons (core/make-bthreads grid-id rows->html)
                               (for [{:keys [bthreads]} features
                                     :when bthreads]
                                 (bthreads grid-id config)))
                [bthread-name bthread] bthreads]
            [[grid-id bthread-name] bthread]))))

(defn- check-features
  "Throw if two features, or a feature and the core, use the same name. One would
  replace the other without a word."
  [{:keys [config features]}]
  (let [parts {:id :core
               :client-events core/client-events
               :bthreads (fn [_ _] (core/make-bthreads :grid (constantly "")))}
        names (for [{:keys [id sql client-events bthreads]} (cons parts features)
                    [kind names] {"ID" [id]
                                  "part" (keys sql)
                                  "client event" (when client-events
                                                   (keys (client-events config)))
                                  "bthread" (when bthreads
                                              (keys (bthreads :grid config)))}
                    used-name names]
                [kind used-name])]
    (doseq [[[kind used-name] uses] (frequencies names)
            :when (< 1 uses)]
      (throw (ex-info (str "Two features of the grid " (pr-str (:label config))
                           " have the " kind " " used-name)
                      {:kind kind :name used-name})))))

(defn- add-leads
  "Find the cells that features put before the columns."
  [{:keys [config features] :as grid}]
  (let [leads (into [] (keep #(% config)) (keep :lead-column features))]
    (assoc grid
           :leads leads
           :config (assoc config :lead-widths (mapv :width leads)))))

(defn make-grid
  "Return a grid, for use in `make-page`. This asks the database about the source,
  and throws if the config does not fit it.

  `config` is plain data:
  - `:label` names the grid for screen readers
  - `:class` is for your own CSS
  - `:source` is `{:table :name}`, `{:table [:schema :name]}`, or
    `{:sql [\"select ...\" & params]}`
  - `:columns` is a vector of `{:id :label}`, with `:column` if the database's
    name differs from the ID, and `:class` for CSS. A column can also have
    - `:format`, a pattern of Java's `DecimalFormat` for a number, such as
      `\"#,##0.0\"`, or of its `DateTimeFormatter` for a date or a time, such as
      `\"d MMM yyyy\"`
    - `:sort?`, true if users may sort by it
    - `:filter`, a set of the ways in which users may filter it: `:=`,
      `:contains`, `:>`, `:>=`, `:<`, `:<=`, `:between` and `:in`. Which of them
      suit depends on the column's type
    - `:options`, a vector of values for users to choose from. The filter is then
      `#{:=}` for one or `#{:in}` for several
    - `:group?`, true if users may group by it
    - `:aggregates`, a vector of what to show for a group: `:sum`, `:avg`, `:min` and
      `:max` for a number, and the last two for a date or a time. Groups sort by the
      first of them
    - `:hidden?`, true if it does not show until the user asks for it. The rows in the
      browser have it anyway, so do not use this for what a user may not see
  - `:row-key` lists the database columns that identify a row. Without it, the
    database may give rows in another order for each page, so that some are shown
    twice and others never
  - `:sort` is the order to begin with, such as `[[:seen-at :desc]]`
  - `:page-size` is the number of rows to show, 50 by default
  - `:page-sizes` are the sizes to choose from
  - `:max-group-depth` is the most columns to group by at once, 3 by default
  - `:group-page-size` is the number of rows on a page of an open group, 50 by default
  - `:max-open-groups` is the most groups that are open at once, 10 by default. Opening
    another closes the oldest. Each is a query when the rows change
  - `:count` is `:exact`, or `:none` for a source that is too large to count
  - `:timeout-seconds` is the most time that a query may take, 10 by default
  - `:selection` lets users select rows, and copy them. `{:max 1000}` is the most at once,
    and the default. The grid needs a `:row-key`. When it changes, the page's program has
    the event `:data-grid/selection-changed`, with the keys as `:row-keys`
  - `:export` lets users download the rows as CSV. It has the defaults
    `{:max-rows 100000 :timeout-seconds 60}`, and needs `export-handler`

  Options:
  - `:datasource` is anything that next.jdbc can query. Queries run at the same
    time, so give it a datasource and not a connection
  - `:scope` takes the Ring request of a browser's connection, and returns a
    HoneySQL condition that every query of that connection has, or nil. Use it
    for what a tenant or user may see
  - `:cells` draws the cells of some columns, as `{column-id {:render f}}`. The
    function gets a map and returns Hiccup, on the server. The map has the
    `:value` from the database, its `:text`, and the `:row`, with a value for each
    column's ID. `:needs` is a set of other columns that the row must have, which
    the grid may not show. If the function throws, the cell shows the text.
    Prefer the text to the value, which may not be a string: Hiccup takes a map
    for attributes. Do not let the database decide the whole of a link
  - `:dialect` has what differs for a database other than DuckDB and PostgreSQL.
    It is merged over `pavlov-data-grid.sql/default-dialect`
  - `:features` replaces `default-features`"
  [config {:keys [datasource scope cells dialect features]
           :or {features default-features}}]
  (let [grid {:datasource datasource
              :scope scope
              :cells cells
              :dialect (merge sql/default-dialect dialect)
              :features features}
        grid (assoc grid :config
                    (config/prepare config grid
                                    #(db/source-columns (assoc grid :config %))))]
    (check-features grid)
    (add-leads grid)))

(defn- check-page-events
  "The grids and Pavlov have events that no browser may send, such as those with
  parts of a query."
  [page-events]
  (doseq [event-type (keys page-events)]
    (when (or (not (qualified-keyword? event-type))
              (re-find #"^(data-grid|pavlov|tech\.thomascothran\.pavlov)(\.|$)"
                       (namespace event-type)))
      (throw (ex-info (str "An event of the page needs a namespace of its own, which "
                           (pr-str event-type) " does not have")
                      {:type event-type})))))

(defn make-page
  "Return a page of `:grids`, a map of grid ID to grid. They share one WebSocket
  and one bprogram. A grid may appear under two IDs.

  `:bthreads` adds behavior of your own to that program, such as a link between
  two grids. It takes the Ring request of a browser's connection, and returns
  `{name bthread}`. Make new bthreads each time. A name may not be a vector that
  starts with a grid's ID, because the grids use those.

  `:client-events` names the events of your own that a browser may send, as a map
  of event type to Malli entries, such as
  `{:orders/order-opened [[:id :int]]}`. Everything else is dropped. See
  `send-on` for the markup. A user can send any event that this allows, with any
  value, so your bthreads must still decide whether they may.

  `:export-path` is where `export-handler` is, `\"/export/\"` by default."
  [{:keys [grids bthreads client-events export-path]
    :or {export-path "/export/"}}]
  (check-page-events client-events)
  (doseq [grid-id (keys grids)]
    ;; It is also part of the HTML and of CSS selectors.
    (when-not (view/html-id? grid-id)
      (throw (ex-info (str "A grid's ID must be a keyword of letters, digits, - and"
                           " _, not " (pr-str grid-id))
                      {:grid/id grid-id}))))
  {:grids grids
   :bthreads bthreads
   :client-events client-events
   :export-path export-path
   :exports (export/make-store)})

(defn send-on
  "The attributes with which an element sends an event of the page to the server.
  `dom-event` is `:click`, `:change` or another that Pavlov listens for:

  ```clojure
  [:button (grid/send-on :click {:type :orders/order-opened :id 42}) \"Open\"]
  ```

  An input adds what is in it, as `:value`."
  [dom-event event]
  {(keyword (str "pavlov-on-" (name dom-event))) view/message-type
   :pavlov-send (view/message event)})

(defn shell
  "Hiccup for one of the page's grids."
  [page grid-id]
  (html/shell grid-id (get-in page [:grids grid-id])))

(defn- scopes
  [grids request]
  (into {}
        (for [[grid-id {:keys [scope]}] grids
              :when scope]
          [grid-id (scope request)])))

(defn- make-page-bthreads
  "The bthreads of one browser's program."
  [{:keys [grids bthreads]} request]
  (into (if bthreads (bthreads request) {})
        (mapcat (fn [[grid-id grid]]
                  (make-bthreads grid-id grid)))
        grids))

(defn- make-event-parser
  "What decides which messages of a browser become events."
  [{:keys [grids client-events]}]
  (client-events/make-parser (update-vals grids grid-client-events) client-events))

(defn websocket-handler
  "The Ring handler for the page's WebSocket. It does not check who is asking:
  wrap it in middleware for the origin and for authentication."
  [{:keys [grids export-path exports] :as page}]
  (connection/make-handler
   {:make-bthreads (partial make-page-bthreads page)
    :parse-event (make-event-parser page)
    :make-subscribers (fn [request]
                        (let [scopes (scopes grids request)]
                          {:data-grid/db
                           (db/make-subscriber {:grids grids :scopes scopes})
                           :data-grid/export
                           (export/make-subscriber {:grids grids
                                                    :scopes scopes
                                                    :path export-path
                                                    :!store exports})}))}))

(defn export-handler
  "The Ring handler for the page's downloads, for every address that starts with its
  `:export-path`. An address works once, for a minute, and has what the user could see when
  they clicked. Wrap it in the same authentication as the page.

  The server that has the browser's WebSocket must also get this request, because nothing
  is stored elsewhere."
  [{:keys [exports]}]
  (export/make-handler exports))
