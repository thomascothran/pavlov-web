(ns pavlov-web-data-grid.model.progress
  "What must always happen in the end. While a bid is `:hot`, the program may not stop or
  go around in circles.

  These bthreads only wait and request nothing, so they are not environment bthreads. The
  user who sends is in `model.environment.incoming`."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-send-submits-the-query
  "However the user has sorted, sending always submits a query."
  []
  (b/scenario
   [{:wait-where {:grid/send {:grid/id "my-tasks"}}}
    (fn [_]
      {:bid       {:wait-where {:grid/query-submitted {:grid/id "my-tasks"}}
                   :hot        true}
       :next-step :first})]))

(defn make-bthreads
  []
  {::send-submits-the-query (make-send-submits-the-query)})
