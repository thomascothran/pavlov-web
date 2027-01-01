(ns pavlov-web-data-grid.client
  "The browser's bthreads for one grid. They hold the query, submit it, and apply the
  answer. The server does the rest.

  Nothing here touches the browser, so these can be tested and model checked on the JVM
  with the server's bthreads.

  Squint maps are JavaScript objects, so every map key here is a keyword or a string."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn make-submit-query
  "Hold the grid's query, and submit it each time it is time to send."
  [grid-id query]
  (b/scenario
   [(fn [{:keys [state]}]
      {:bid {:wait-where {:grid/send {:grid/id (:grid/id state)}}}})

    (fn [{:keys [state]}]
      (let [state' (update state :request-id inc)]
        {:bid       {:request #{{:type       :grid/query-submitted
                                 :grid/id    (:grid/id state')
                                 :request-id (:request-id state')
                                 :query      (:query state')}}}
         :state     state'
         :next-step :first}))]
   {:initial-state {:grid/id grid-id :query query :request-id 0}}))

(defn- make-apply-answer
  "Apply whatever the server draws for one request, until the grid submits another. One
  request can be drawn twice: first its rows, and later its total."
  [grid-id request-id]
  (b/scenario
   [(fn [{:keys [state]}]
      {:bid {:wait-where {:grid/drawn {:grid/id    (:grid/id state)
                                       :request-id (:request-id state)}}}})

    (fn [{:keys [event]}]
      {:bid       {:request #{{:type :pavlov.web.dom/ops
                               :ops  (:ops event)}}}
       :next-step :first})]
   {:initial-state {:grid/id grid-id :request-id request-id}
    :until-where   {:grid/query-submitted {:grid/id grid-id}}}))

(defn make-apply-latest-answer
  "Listen for the answer to each request the grid submits. Submitting a request ends the
  listener for the one before, so an old answer that arrives late is ignored."
  [grid-id]
  (b/scenario
   [(fn [{:keys [state]}]
      {:bid {:wait-where {:grid/query-submitted {:grid/id (:grid/id state)}}}})

    (fn [{:keys [event state]}]
      {:bid       {:wait-where {:grid/query-submitted {:grid/id (:grid/id state)}}
                   :bthreads   {(str "apply-answer:" (:grid/id event) ":" (:request-id event))
                                (make-apply-answer (:grid/id event) (:request-id event))}}
       :next-step :current})]
   {:initial-state {:grid/id grid-id}}))

(defn make-bthreads
  "The bthreads for one grid. `query` is the first query, which comes with the page."
  [grid-id query]
  {(str "submit-query:" grid-id)        (make-submit-query grid-id query)
   (str "apply-latest-answer:" grid-id) (make-apply-latest-answer grid-id)})
