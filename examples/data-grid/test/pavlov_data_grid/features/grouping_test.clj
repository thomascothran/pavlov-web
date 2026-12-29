(ns pavlov-data-grid.features.grouping-test
  "Grouping in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.grouping :as grouping]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private config
  {:max-group-depth 2
   :columns [{:id :region :label "Region" :group? true}
             {:id :status :label "Status" :group? true}
             {:id :day :label "Day" :group? true}
             {:id :node :label "Node"}]})

(defn- run
  "What is announced after `events`, as `:parts`, and what the DOM ops set."
  [events]
  (let [!parts (atom [])
        !ops (atom {})
        program (bp/make-program!
                 ((:bthreads grouping/feature) :g config)
                 {:subscribers
                  {:seen (fn [event _program]
                           (when (= :data-grid/part-changed (:type event))
                             (swap! !parts conj ((juxt :value :affects :params) event)))
                           (doseq [{:keys [selector member value args]}
                                   (get-in event [:event :ops])]
                             (swap! !ops assoc
                                    [(subs selector (count "[data-grid-id=\"g\"] .data-grid__"))
                                     (if (= "setAttribute" member) (first args) member)]
                                    (if (= "setAttribute" member) (second args) value))))}})]
    (doseq [event events]
      (bp/submit-event! program (assoc event :grid/id :g)))
    @(bp/stop! program)
    {:parts @!parts :ops @!ops}))

(defn- add [column] {:type :data-grid/grouping-added :column column})
(defn- drop-column [column] {:type :data-grid/grouping-removed :column column})
(defn- view [& columns]
  {:type :data-grid/view-restored :params (mapv #(vector "group" %) columns)})

(deftest columns-are-added-and-removed
  (is (= [[[] #{} []]
          [[:status] #{:rows} [["group" "status"]]]
          [[:status :region] #{:rows} [["group" "status"] ["group" "region"]]]
          [[:region] #{:rows} [["group" "region"]]]]
         (:parts (run [(add :status) (add :region) (drop-column :status)]))))
  (testing "not twice, nor deeper than the config allows"
    (is (= [[] [:status] [:status :region]]
           (map first (:parts (run [(add :status) (add :status) (add :region) (add :day)
                                    (drop-column :day)])))))))

(deftest a-view-is-restored-without-what-is-not-allowed
  (is (= [[[] #{} []]
          [[:day :region] #{} [["group" "day"] ["group" "region"]]]]
         (:parts (run [(view "node" "day" "day" "nonsense" "region" "status")]))))
  (testing "and a view without groups has none"
    (is (= [[] [:day] []]
           (map first (:parts (run [(add :day) (view)])))))))

(deftest the-bar-shows-the-grouping
  (let [connected {:type :pavlov.web.server/connected}
        chip #(str "group-chip[data-place=\"" % "\"]")
        choice #(str "group-choice[data-column=\"" % "\"]")]
    (testing "a chip for each column, which removes it"
      (let [ops (:ops (run [connected (add :status) (add :region) (drop-column :status)]))]
        (is (= "Region" (ops [(chip 0) "textContent"])))
        (is (= "{:type :data-grid/grouping-removed, :grid/id :g, :column :region}"
               (ops [(chip 0) "pavlov-send"])))
        (is (= [false true] (map #(ops [(chip %) "hidden"]) [0 1])))
        (is (= {"region" true "status" false "day" false}
               (into {} (for [id ["region" "status" "day"]]
                          [id (ops [(choice id) "hidden"])]))))
        (testing "after which the focus is on the button to add one"
          (is (contains? ops ["add-group" "focus"])))))
    (testing "without room for more, there is no button to add one"
      (let [ops (:ops (run [connected (add :status) (add :region)]))]
        (is (true? (ops ["add-group" "hidden"])))
        (is (contains? ops [(chip 1) "focus"]))))
    (testing "a link does not take the focus"
      (is (not-any? #(= "focus" (second %))
                    (keys (:ops (run [connected (view "day")]))))))))
