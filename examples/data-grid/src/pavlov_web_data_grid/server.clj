(ns pavlov-web-data-grid.server
  "The server's bthreads. They check each query, and draw its result. They do not know
  which database runs the query, or what the grid looks like."
  (:require [pavlov-web-data-grid.query :as query]
            [tech.thomascothran.pavlov.bthread :as b]))

;; ---------------------------------------------------------------------------
;; Check the query

(defn- make-run-allowed-query
  "Ask the backend to run the query, unless it has problems."
  [submitted view problems]
  (b/scenario
   [(fn [{:keys [state]}]
      (let [{:keys [submitted view problems]} state]
        {:bid (when (empty? problems)
                {:request #{{:type       :grid/run-query!
                             :grid/id    (:grid/id submitted)
                             :request-id (:request-id submitted)
                             :view       view
                             :query      (:query submitted)}}})}))]
   {:initial-state {:submitted submitted :view view :problems problems}}))

(defn- make-reject-query
  "Say what is wrong with the query, if it has problems."
  [submitted problems]
  (b/scenario
   [(fn [{:keys [state]}]
      (let [{:keys [submitted problems]} state]
        {:bid (when (seq problems)
                {:request #{{:type       :grid/query-rejected
                             :grid/id    (:grid/id submitted)
                             :request-id (:request-id submitted)
                             :problems   problems}}})}))]
   {:initial-state {:submitted submitted :problems problems}}))

(defn make-check-queries
  "Check each submitted query against its view. `views` and `data-sources` are maps, by
  name."
  [views data-sources]
  (b/scenario
   [{:wait-on #{:grid/query-submitted}}

    (fn [{:keys [event state]}]
      (let [{:grid/keys [id] :keys [request-id query]} event
            view        (get-in state [:views (:query/name query)])
            data-source (get-in state [:data-sources (:view/data-source view)])
            problems    (vec (query/query-problems data-source view query))]
        {:bid       {:wait-on  #{:grid/query-submitted}
                     :bthreads {[::run-allowed-query id request-id]
                                (make-run-allowed-query event view problems)

                                [::reject-query id request-id]
                                (make-reject-query event problems)}}
         :next-step :current}))]
   {:initial-state {:views views :data-sources data-sources}}))

;; ---------------------------------------------------------------------------
;; Draw the result

(defn- make-draw-result
  "Draw the result of one query when it arrives."
  [run-query draw]
  (b/scenario
   [(fn [{:keys [state]}]
      {:bid {:wait-where {:grid/query-succeeded
                          (select-keys (:run-query state) [:grid/id :request-id])}}})

    (fn [{:keys [event state]}]
      (let [{:keys [run-query draw]} state]
        {:bid {:request #{{:type       :grid/drawn
                           :grid/id    (:grid/id event)
                           :request-id (:request-id event)
                           :ops        (draw {:grid/id (:grid/id event)
                                              :view    (:view run-query)
                                              :query   (:query run-query)
                                              :result  (:result event)})}}}}))]
   {:initial-state {:run-query run-query :draw draw}}))

(defn make-draw-results
  "Draw the result of each query that is run. `draw` decides what the grid looks like.
  It takes a map of `:grid/id`, `:view`, `:query` and `:result`, and returns DOM ops."
  [draw]
  (b/scenario
   [{:wait-on #{:grid/run-query!}}

    (fn [{:keys [event state]}]
      {:bid       {:wait-on  #{:grid/run-query!}
                   :bthreads {[::draw-result (:grid/id event) (:request-id event)]
                              (make-draw-result event (:draw state))}}
       :next-step :current})]
   {:initial-state {:draw draw}}))

(defn make-bthreads
  [{:keys [views data-sources draw]}]
  {::check-queries (make-check-queries views data-sources)
   ::draw-results  (make-draw-results draw)})
