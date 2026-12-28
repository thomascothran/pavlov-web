(ns pavlov-web-example.data-grid.core
  "The bthreads that every grid has. Each one waits only for its own grid's
  events, because a page's grids share one bprogram."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-query-bthread
  "Ask for the grid's rows once the browser is connected."
  [grid-id]
  (b/scenario
   [{:wait-on #{:pavlov.web.server/connected}}
    {:request #{{:type :data-grid/query-requested
                 :grid/id grid-id
                 :request/id 1}}}]))

(defn- make-rows-bthread
  "Show the result of each query, or that it failed."
  [grid-id {:keys [rows-ops failure-ops]}]
  (b/scenario
   [{:wait-where {:data-grid/query-requested {:grid/id grid-id}}}
    (fn [{:keys [event]}]
      (let [this-query (select-keys event [:grid/id :request/id])]
        {:bid {:wait-where {:data-grid/rows-loaded this-query
                            :data-grid/query-failed this-query}}}))
    (fn [{:keys [event]}]
      {:bid {:request #{{:type :pavlov.web.server/send-event
                         :event {:type :pavlov.web.dom/ops
                                 :ops (if (= :data-grid/rows-loaded (:type event))
                                        (rows-ops grid-id (:rows event))
                                        (failure-ops grid-id))}}}}
       :next-step :first})]))

(defn make-bthreads
  "Return `{name bthread}` for one grid.

  `render` has the functions that draw it. Both return DOM ops:
  - `:rows-ops` takes the grid ID and the rows
  - `:failure-ops` takes the grid ID"
  [grid-id render]
  {[grid-id :query] (make-query-bthread grid-id)
   [grid-id :rows] (make-rows-bthread grid-id render)})
