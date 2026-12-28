(ns pavlov-web-example.data-grid.grid
  "Make grids from configs, and pages from grids. See PLAN.md."
  (:require [pavlov-web-example.data-grid.connection :as connection]
            [pavlov-web-example.data-grid.core :as core]
            [pavlov-web-example.data-grid.db :as db]
            [pavlov-web-example.data-grid.html :as html]))

(defn make-grid
  "Return a grid, for use in `make-page`.

  `config` is plain data:
  - `:label` names the grid for screen readers
  - `:source` is `{:table :name}`, `{:table [:schema :name]}`, or
    `{:sql [\"select ...\" & params]}`
  - `:columns` is a vector of `{:id :label}`, with `:column` if the database's
    name differs from the ID, and `:class` for CSS
  - `:row-key` lists the columns that identify a row, and sets the order
  - `:page-size` is the number of rows to show

  `:datasource` is anything that next.jdbc can query."
  [config {:keys [datasource]}]
  {:config config
   :datasource datasource})

(defn make-page
  "Return a page of `:grids`, a map of grid ID to grid. They share one WebSocket
  and one bprogram. A grid may appear under two IDs."
  [{:keys [grids]}]
  {:grids grids})

(defn shell
  "Hiccup for one of the page's grids."
  [page grid-id]
  (html/shell grid-id (get-in page [:grids grid-id])))

(defn- make-bthreads
  [{:keys [grids]}]
  (into {}
        (mapcat (fn [[grid-id grid]]
                  (core/make-bthreads grid-id (html/make-render grid))))
        grids))

(defn websocket-handler
  "The Ring handler for the page's WebSocket. It does not check who is asking:
  wrap it in middleware for the origin and for authentication."
  [{:keys [grids] :as page}]
  (connection/make-handler
   {:make-bthreads (fn [_request] (make-bthreads page))
    ;; Nothing in the grid can be clicked yet, so no message is accepted.
    :parse-event (constantly nil)
    :subscribers {:data-grid/db (db/make-subscriber grids)}}))
