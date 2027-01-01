(ns pavlov-web-data-grid.model.environment.state
  "Stands in for the database."
  (:require [pavlov-web-data-grid.example-results :as example-results]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private results
  "What the database can find for each view: some rows, or none."
  {:tasks    [example-results/normal example-results/searched]
   :projects [example-results/another-view example-results/searched]})

(defn- make-answer-query
  "Answer one query. It can take any time, so a later query may be answered first."
  [{:grid/keys [id] :keys [request-id query]}]
  (b/with-priority bp/external-priority
    (b/scenario
     [{:request (into #{}
                      (map (fn [result]
                             {:type       :grid/query-succeeded
                              :grid/id    id
                              :request-id request-id
                              :result     result}))
                      (results (:query/name query)))}])))

(defn- make-database
  []
  (b/scenario
   [{:wait-on #{:grid/run-query!}}
    (fn [{:keys [event]}]
      {:bid       {:wait-on  #{:grid/run-query!}
                   :bthreads {[::answer-query (:grid/id event) (:request-id event)]
                              (make-answer-query event)}}
       :next-step :current})]))

(defn make-bthreads
  []
  {::database (make-database)})
