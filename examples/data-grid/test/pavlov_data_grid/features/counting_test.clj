(ns pavlov-data-grid.features.counting-test
  "Counting in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.counting :as counting]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- events-after
  "The counts asked for and the totals announced after `events`."
  [events]
  (let [!seen (atom [])
        program (bp/make-program!
                 ((:bthreads counting/feature) :g {:count :exact})
                 {:subscribers
                  {:seen (fn [{:keys [type purpose parts total] id :request/id} _program]
                           (cond
                             (= [:data-grid/query-requested :count] [type purpose])
                             (swap! !seen conj [:count id parts])

                             (= :data-grid/total-changed type)
                             (swap! !seen conj [:total total])))}})]
    (doseq [event events]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    @!seen))

(defn- page-query [parts]
  {:type :data-grid/query-requested :purpose :rows :parts parts})

(defn- answer [id total]
  {:type :data-grid/count-loaded :purpose :count :request/id id :total total})

(deftest counts-when-the-rows-change
  (testing "once, for the parts of the first query, and not for another page"
    (is (= [[:count 1 {:page 1}] [:total 9]]
           (events-after [(page-query {:page 1}) (page-query {:page 2}) (answer 1 9)]))))
  (testing "again when other rows match"
    (is (= [[:count 1 {}] [:total 9] [:count 2 {:other 1}] [:total 3]]
           (events-after [(page-query {})
                          (answer 1 9)
                          (view/part-changed :g :other 1 #{:rows})
                          (page-query {:other 1})
                          (answer 2 3)]))))
  (testing "and not for a change in order"
    (is (= [[:count 1 {}] [:total 9]]
           (events-after [(page-query {})
                          (answer 1 9)
                          (view/part-changed :g :other 1 #{:order})
                          (page-query {:other 1})])))))

(deftest an-old-count-is-dropped
  (is (= [[:count 1 {}] [:count 2 {}] [:total 3]]
         (events-after [(page-query {})
                        (view/part-changed :g :other 1 #{:rows})
                        (page-query {})
                        (answer 1 9)
                        (answer 2 3)]))))

(deftest a-failed-count-leaves-the-total-unknown
  (is (= [[:count 1 {}] [:total nil]]
         (events-after [(page-query {})
                        {:type :data-grid/query-failed :purpose :count :request/id 1}]))))

(defn- row-count-after
  "What screen readers hear as the number of rows."
  [answer]
  (let [!ops (atom [])
        program (bp/make-program!
                 ((:bthreads counting/feature) :g {:count :exact :header-row-count 2})
                 {:subscribers
                  {:ops (fn [{:keys [type event]} _program]
                          (when (= :pavlov.web.server/send-event type)
                            (swap! !ops into (:ops event))))}})]
    (doseq [event [(page-query {}) answer]]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    (last (keep (fn [{[attribute value] :args}]
                  (when (= "aria-rowcount" attribute) value))
                @!ops))))

(deftest screen-readers-hear-the-number-of-rows
  (testing "with those of the headings"
    (is (= "11" (row-count-after (answer 1 9)))))
  (testing "but not that of groups, or one that is unknown"
    (is (= "-1" (row-count-after (assoc (answer 1 9) :group-by :region))))
    (is (= "-1" (row-count-after {:type :data-grid/query-failed
                                  :purpose :count :request/id 1})))))
