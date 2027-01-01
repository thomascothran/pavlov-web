(ns pavlov-web-data-grid.table
  "Draw a result as a plain HTML table. To make the grid look different, give the
  server's bthreads another function in place of `draw`."
  (:require [dev.onionpancakes.chassis.core :as html]))

(defn- table
  [{:keys [view query result]}]
  (let [labels  (into {} (map (juxt :name :label)) (:view/columns view))
        columns (:query/columns query)]
    [:table
     [:thead
      [:tr (for [column columns]
             [:th {:scope "col"} (labels column)])]]
     [:tbody
      (for [row (:result/rows result)]
        [:tr (for [column columns]
               [:td (get row column)])])]]))

(defn draw
  "DOM ops that put the result in the grid's `.rows` element, in place of what was
  there. Chassis escapes the text."
  [{:grid/keys [id] :as grid}]
  [{:selector (str "#" id " .rows")
    :kind     :set
    :member   "innerHTML"
    :value    (html/html (table grid))}])
