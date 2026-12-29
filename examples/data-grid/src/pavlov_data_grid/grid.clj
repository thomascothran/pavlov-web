(ns pavlov-data-grid.grid
  "Make grids from configs, and pages from grids. See PLAN.md."
  (:require [pavlov-data-grid.client-events :as client-events]
            [pavlov-data-grid.config :as config]
            [pavlov-data-grid.connection :as connection]
            [pavlov-data-grid.core :as core]
            [pavlov-data-grid.db :as db]
            [pavlov-data-grid.features.conditions :as conditions]
            [pavlov-data-grid.features.counting :as counting]
            [pavlov-data-grid.features.filtering :as filtering]
            [pavlov-data-grid.features.paging :as paging]
            [pavlov-data-grid.features.resume :as resume]
            [pavlov-data-grid.features.sorting :as sorting]
            [pavlov-data-grid.html :as html]
            [pavlov-data-grid.sql :as sql]
            [pavlov-data-grid.view :as view]))

(def default-features
  [resume/feature
   conditions/feature
   sorting/feature
   filtering/feature
   counting/feature
   paging/feature])

(defn- client-events
  "The events that a browser may send to a grid."
  [{:keys [config features]}]
  (into (core/client-events config)
        (map (fn [{:keys [client-events]}]
               (when client-events (client-events config))))
        features))

(defn- make-bthreads
  "The bthreads of one grid, with the grid's ID in their names."
  [grid-id {:keys [config features] :as grid}]
  (into {}
        (for [bthreads (cons (core/make-bthreads grid-id (html/make-rows->html grid))
                             (for [{:keys [bthreads]} features
                                   :when bthreads]
                               (bthreads grid-id config)))
              [bthread-name bthread] bthreads]
          [[grid-id bthread-name] bthread])))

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

(defn make-grid
  "Return a grid, for use in `make-page`. This asks the database about the source,
  and throws if the config does not fit it.

  `config` is plain data:
  - `:label` names the grid for screen readers
  - `:source` is `{:table :name}`, `{:table [:schema :name]}`, or
    `{:sql [\"select ...\" & params]}`
  - `:columns` is a vector of `{:id :label}`, with `:column` if the database's
    name differs from the ID, and `:class` for CSS. A column can also have
    - `:sort?`, true if users may sort by it
    - `:filter`, a set of the ways in which users may filter it: `:=`,
      `:contains`, `:>`, `:>=`, `:<`, `:<=`, `:between` and `:in`. Which of them
      suit depends on the column's type
    - `:options`, a vector of values for users to choose from. The filter is then
      `#{:=}` for one or `#{:in}` for several
  - `:row-key` lists the database columns that identify a row. Without it, the
    database may give rows in another order for each page, so that some are shown
    twice and others never
  - `:sort` is the order to begin with, such as `[[:seen-at :desc]]`
  - `:page-size` is the number of rows to show, 50 by default
  - `:page-sizes` are the sizes to choose from
  - `:count` is `:exact`, or `:none` for a source that is too large to count
  - `:timeout-seconds` is the most time that a query may take, 10 by default

  Options:
  - `:datasource` is anything that next.jdbc can query. Queries run at the same
    time, so give it a datasource and not a connection
  - `:scope` takes the Ring request of a browser's connection, and returns a
    HoneySQL condition that every query of that connection has, or nil. Use it
    for what a tenant or user may see
  - `:dialect` has what differs for a database other than DuckDB and PostgreSQL.
    It is merged over `pavlov-data-grid.sql/default-dialect`
  - `:features` replaces `default-features`"
  [config {:keys [datasource scope dialect features]
           :or {features default-features}}]
  (let [grid {:datasource datasource
              :scope scope
              :dialect (merge sql/default-dialect dialect)
              :features features}
        grid (assoc grid :config
                    (config/prepare config features
                                    #(db/source-columns (assoc grid :config %))))]
    (check-features grid)
    grid))

(defn make-page
  "Return a page of `:grids`, a map of grid ID to grid. They share one WebSocket
  and one bprogram. A grid may appear under two IDs.

  `:bthreads` adds behavior of your own to that program, such as a link between
  two grids. It takes the Ring request of a browser's connection, and returns
  `{name bthread}`. Make new bthreads each time. A name may not be a vector that
  starts with a grid's ID, because the grids use those."
  [{:keys [grids bthreads]}]
  (doseq [grid-id (keys grids)]
    ;; It is also part of the HTML and of CSS selectors.
    (when-not (view/html-id? grid-id)
      (throw (ex-info (str "A grid's ID must be a keyword of letters, digits, - and"
                           " _, not " (pr-str grid-id))
                      {:grid/id grid-id}))))
  {:grids grids
   :bthreads bthreads})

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

(defn websocket-handler
  "The Ring handler for the page's WebSocket. It does not check who is asking:
  wrap it in middleware for the origin and for authentication."
  [{:keys [grids bthreads]}]
  (connection/make-handler
   {:make-bthreads (fn [request]
                     (into (if bthreads (bthreads request) {})
                           (mapcat (fn [[grid-id grid]]
                                     (make-bthreads grid-id grid)))
                           grids))
    :parse-event (client-events/make-parser (update-vals grids client-events))
    :make-subscribers (fn [request]
                        {:data-grid/db
                         (db/make-subscriber {:grids grids
                                              :scopes (scopes grids request)})})}))
