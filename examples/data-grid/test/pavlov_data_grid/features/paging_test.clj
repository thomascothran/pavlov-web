(ns pavlov-data-grid.features.paging-test
  "Paging in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.paging :as paging]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- pages-after
  "The pages that paging announces after `events`."
  [events]
  (let [!pages (atom [])
        bthreads ((:bthreads paging/feature) :g {:page-size 50 :page-sizes [100]})
        program (bp/make-program!
                 bthreads
                 {:subscribers
                  {:pages (fn [event _program]
                            (when (= [:g :page] ((juxt :grid/id :part) event))
                              (swap! !pages conj
                                     (mapv (:value event) [:number :size]))))}})]
    (doseq [event events]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    @!pages))

(defn- request [number]
  {:type :data-grid/page-requested :value number})

(defn- total [n]
  {:type :data-grid/total-changed :total n})

(defn- other-part [affects]
  (view/part-changed :g :other nil affects))

(deftest pages
  (testing "it announces where it starts"
    (is (= [[1 50]] (pages-after []))))
  (testing "it follows requests, and says nothing twice"
    (is (= [[1 50] [3 50]] (pages-after [(request 3) (request 3)]))))
  (testing "there is no page before the first"
    (is (= [[1 50] [2 50] [1 50]] (pages-after [(request 2) (request -4)]))))
  (testing "there is none after the last, once it is known"
    (is (= [[1 50] [9 50]] (pages-after [(request 9)])))
    (is (= [[1 50] [3 50]] (pages-after [(total 101) (request 9)])))
    (is (= [[1 50] [2 50]] (pages-after [(total 100) (request 9)])))
    (is (= [[1 50]] (pages-after [(total 0) (request 9)]))))
  (testing "another size keeps the first row in view"
    (is (= [[1 50] [5 50] [3 100]]
           (pages-after [(request 5)
                         {:type :data-grid/page-size-changed :value 100}])))))

(defn- restore [& params]
  {:type :data-grid/view-restored :params (vec params)})

(deftest a-restored-page
  (is (= [[1 50] [3 100]]
         (pages-after [(restore ["page" "3"] ["size" "100"])])))
  (testing "stays when the other parts are restored too"
    (is (= [[1 50] [3 50]]
           (pages-after [(restore ["page" "3"]) (other-part #{})]))))
  (testing "is the default for what a link has wrong"
    (doseq [params [[["page" "0"]] [["page" "-1"]] [["page" "x"] ["size" "7"]]
                    [["page" "9999999999999999999999"]] [["sort" "page"]]]]
      (is (= [[1 50] [2 50] [1 50]]
             (pages-after [(request 2) (apply restore params)])))))
  (testing "is the last one if there are fewer"
    (is (= [[1 50] [9 50] [3 50]]
           (pages-after [(total 1000) (restore ["page" "9"]) (total 101)])))))

(deftest other-parts
  (testing "new rows or a new order lead back to the first page"
    (doseq [kind [:rows :order]]
      (is (= [[1 50] [4 50] [1 50]]
             (pages-after [(request 4) (other-part #{kind})])))))
  (testing "nothing else does"
    (is (= [[1 50] [4 50]]
           (pages-after [(request 4) (other-part #{:columns}) (other-part #{})]))))
  (testing "new rows have another last page"
    (is (= [[1 50] [9 50]]
           (pages-after [(total 100) (other-part #{:rows}) (request 9)]))))
  (testing "another grid's events change nothing"
    (is (= [[1 50] [4 50]]
           (pages-after [(request 4)
                         (assoc (other-part #{:rows}) :grid/id :another)
                         (assoc (request 7) :grid/id :another)])))))
