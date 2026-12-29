(ns pavlov-data-grid.features.copying-test
  "Copying in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.copying :as copying]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- run
  "The queries and the answers after `events`."
  [& events]
  (let [!seen (atom [])
        program (bp/make-program!
                 ((:bthreads copying/feature) :g {:selection {:max 9}
                                                  :rows->text (fn [columns rows]
                                                                (pr-str columns rows))})
                 {:subscribers
                  {:seen (fn [{:keys [type parts row-keys event] id :request/id} _program]
                           (case type
                             :data-grid/query-requested
                             (swap! !seen conj [:query id parts row-keys])
                             :pavlov.web.server/send-event
                             (swap! !seen conj [:answer (:count event) (:text event)])
                             nil))}})]
    (doseq [event events]
      (bp/submit-event! program (assoc event :grid/id :g)))
    @(bp/stop! program)
    @!seen))

(def ^:private copy {:type :data-grid/copy-requested})

(defn- answer [id & rows]
  {:type :data-grid/rows-loaded :purpose :copy :request/id id :columns [:a] :rows rows})

(defn- select [& ids]
  {:type :data-grid/selection-changed :row-keys (mapv #(hash-map :id %) ids)})

(deftest the-selected-rows-are-loaded-and-sent
  (is (= [[:query 1 {:sort 2} [{:id 7}]]
          [:answer 1 "[:a] ({:a 1})"]]
         (run (view/part-changed :g :sort 1 #{:order})
              (view/part-changed :g :sort 2 #{:order})
              (select 6 7) (select 7) copy (answer 1 {:a 1})))))

(deftest a-failure-is-an-answer-too
  (is (= [:answer 0 nil]
         (last (run (select 7) copy {:type :data-grid/query-failed :purpose :copy
                                     :request/id 1})))))

(deftest an-old-answer-is-dropped
  (is (= [[:answer 2 "[:a] (2 2)"]]
         (filter #(= :answer (first %))
                 (run (select 7) copy copy (answer 1 1) (answer 2 2 2))))))
