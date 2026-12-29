(ns pavlov-data-grid.db-test
  "Which queries go on, with queries that take far longer than a test."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.browser :as browser]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.db :as db]
            [pavlov-data-grid.grid :as grid]))

(def ^:private config
  {:label "Slow"
   :source {:sql ["select count(*) as id
                   from things a, things b, things c, things d, things e
                   where a.id + b.id + c.id + d.id + e.id > 3"]}
   :timeout-seconds 60
   :columns [{:id :id :label "ID" :group? true}]})

(defn- running
  "The queries that a subscriber has under way, by purpose and group."
  [!started]
  (set (for [[query-key !running] @!started
             :when (:statement @!running)]
         query-key)))

(deftest queries-that-nobody-waits-for-are-cancelled
  (databases/with-each
    (fn [datasource]
      (let [grid (grid/make-grid config {:datasource datasource})
            execute! @#'db/execute!
            !started (atom {})
            ;; The value of the group says which query it is.
            query-key (fn [query] (vec (rest query)))
            log (java.io.StringWriter.)]
        (with-redefs [*err* log
                      db/execute! (fn [!running grid query]
                                    (swap! !started assoc (query-key query) !running)
                                    (execute! !running grid query))]
          (let [subscriber (db/make-subscriber {:grids {:g grid :other grid} :scopes {}})
                send! (fn [event] (subscriber (merge {:grid/id :g} event) nil))
                open! (fn [address]
                        (send! {:type :data-grid/query-requested
                                :purpose :group
                                :group address
                                :request/id 1
                                :parts {:group {:path [[:id (last address)]]
                                                :number 1 :size 5}}}))
                goes-on? (fn [& ids]
                           (let [expected (set (map vector ids))]
                             (browser/wait-for
                              #(= expected
                                  (set (map (comp vec (partial take 1))
                                            (running !started)))))))]
            (doseq [address [[1 10] [1 20] [1 20 21] [1 30]]]
              (open! address))
            (is (goes-on? 10 20 21 30) (pr-str (running !started)))
            (testing "of a group that closes, and of those in it"
              (send! {:type :data-grid/group-closed :group [1 20]})
              (is (goes-on? 10 30)))
            (testing "but not for a group of another grid"
              (send! {:type :data-grid/group-closed :group [1 10] :grid/id :other})
              (Thread/sleep 400)
              (is (goes-on? 10 30)))
            (testing "of a group that is opened again"
              (let [before (get @!started (first (filter #(= 30 (first %))
                                                         (running !started))))]
                (send! {:type :data-grid/group-opened :group [1 30]})
                (is (browser/wait-for #(nil? (:statement @before))))
                (is (goes-on? 10))))
            (testing "of all groups, for a new page"
              (send! {:type :data-grid/query-requested :purpose :rows :request/id 2
                      :parts {:group {:path [[:id 99]] :number 1 :size 5}}})
              (is (goes-on? 99)))
            (testing "of everything, when the browser leaves"
              (send! {:type :pavlov.web.server/disconnected})
              (is (goes-on?)))))
        (testing "which is not a failure"
          (is (= "" (str log))))))))
