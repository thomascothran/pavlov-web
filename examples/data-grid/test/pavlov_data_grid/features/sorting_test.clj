(ns pavlov-data-grid.features.sorting-test
  "Sorting in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.sorting :as sorting]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private config
  {:sort [[:b :desc]]
   :columns [{:id :a :sort? true} {:id :b :sort? true} {:id :c}]})

(defn- parts-after
  "The `[value affects params]` that sorting announces after `events`."
  [events]
  (let [!parts (atom [])
        program (bp/make-program!
                 ((:bthreads sorting/feature) :g config)
                 {:subscribers
                  {:parts (fn [event _program]
                            (when (= [:g :sort] ((juxt :grid/id :part) event))
                              (swap! !parts conj
                                     ((juxt :value :affects :params) event))))}})]
    (doseq [event events]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    @!parts))

(defn- orders-after [& events]
  (map first (rest (parts-after events))))

(defn- click
  ([column] {:type :data-grid/sort-clicked :column column})
  ([column shift?] (assoc (click column) :shift? shift?)))

(defn- restore [& texts]
  {:type :data-grid/view-restored :params (mapv #(vector "sort" %) texts)})

(deftest clicks
  (testing "it begins with the config's order, which is not a change"
    (is (= [[[[:b :desc]] #{} []]] (parts-after []))))
  (testing "a heading goes from ascending to descending, and then to nothing"
    (is (= [[[:a :asc]] [[:a :desc]] []]
           (orders-after (click :a) (click :a) (click :a)))))
  (testing "a plain click leaves only that column"
    (is (= [[[:a :asc]] [[:a :asc] [:b :asc]] [[:b :desc]]]
           (orders-after (click :a) (click :b true) (click :b)))))
  (testing "with Shift, a column keeps its place"
    (is (= [[[:b :desc] [:a :asc]] [[:a :asc]] [[:a :asc] [:b :asc]] [[:a :desc] [:b :asc]]]
           (orders-after (click :a true) (click :b true) (click :b true) (click :a true)))))
  (testing "each is a change of order, with what a link needs"
    (is (= [[[[:a :asc]] #{:order} [["sort" "a.asc"]]]
            [[[:a :desc]] #{:order} [["sort" "a.desc"]]]
            [[] #{:order} [["sort" "none"]]]]
           (rest (parts-after [(click :a) (click :a) (click :a)])))))
  (testing "another grid's click changes nothing"
    (is (empty? (orders-after (assoc (click :a) :grid/id :other))))))

(deftest a-restored-order
  (testing "is not a change, so that the page stays"
    (is (= [[[:a :desc] [:b :asc]] #{} [["sort" "a.desc"] ["sort" "b.asc"]]]
           (last (parts-after [(restore "a.desc" "b.asc")])))))
  (testing "can be no order"
    (is (= [[] #{} [["sort" "none"]]] (last (parts-after [(restore "none")])))))
  (testing "leaves out what is not allowed"
    (is (= [[[:a :asc]]] (orders-after (restore "c.asc" "a.up" "a.asc" "a.desc" "")))))
  (testing "is the config's if nothing is left"
    (doseq [event [(restore) (restore "c.asc") (restore "a; drop table x")]]
      (is (= [[:a :asc] [:b :desc]]
             (mapcat identity (orders-after (click :a) event)))))))

(deftest nothing-to-sort
  (is (nil? ((:bthreads sorting/feature) :g {:sort [] :columns [{:id :a}]})))
  (is (nil? ((:client-events sorting/feature) {:sort [] :columns [{:id :a}]}))))
