(ns pavlov-web-example.data-grid.db
  "Run a grid's queries outside its bprogram."
  (:require [next.jdbc :as jdbc]
            [next.jdbc.result-set :as result-set]
            [pavlov-web-example.data-grid.sql :as sql]
            [tech.thomascothran.pavlov.io :as io])
  (:import (java.util.concurrent ExecutorService Executors ThreadFactory)))

(defonce ^:private executor
  ;; Pavlov's IO uses virtual threads. A driver written in C, such as DuckDB's,
  ;; holds on to the thread under a virtual one for the whole query. There are
  ;; few of those, so slow queries could hold up every other virtual thread.
  (delay
    (Executors/newCachedThreadPool
     (reify ThreadFactory
       (newThread [_ runnable]
         (doto (Thread. ^Runnable runnable "data-grid-query")
           (.setDaemon true)))))))

(defn- fetch-page
  "Return the rows of a page, each a map of column ID to value."
  [{:keys [config datasource]}]
  (let [[_names & rows] (jdbc/execute! datasource
                                       (sql/page-query config)
                                       {:builder-fn result-set/as-unqualified-arrays})
        column-ids (mapv :id (:columns config))]
    (mapv #(zipmap column-ids %) rows)))

(defn- log-failure
  "The message can hold values from the database, so it stays on the server."
  [grid-id error]
  (binding [*out* *err*]
    (println (str "[data-grid] query failed grid=" grid-id
                  " error=" (ex-message error)))))

(defn make-subscriber
  "Return a subscriber that answers each `:data-grid/query-requested` with
  `:data-grid/rows-loaded` or `:data-grid/query-failed`. `grids` is a map of
  grid ID to grid."
  [grids]
  (io/make-subscriber!
   {:data-grid/query-requested
    (fn [{:keys [event on-complete!]}]
      (let [{grid-id :grid/id} event
            answer (select-keys event [:grid/id :request/id])]
        (on-complete!
         {:event (try
                   (assoc answer
                          :type :data-grid/rows-loaded
                          :rows (fetch-page (get grids grid-id)))
                   (catch Throwable error
                     (log-failure grid-id error)
                     (assoc answer :type :data-grid/query-failed)))})))}
   {:dispatch! (fn [task]
                 (.execute ^ExecutorService @executor ^Runnable task))}))
