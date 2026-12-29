(ns pavlov-data-grid.features.exporting-test
  "Exporting in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.exporting :as exporting]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- run
  "What is asked for, and what the browser is told, after `events`."
  [& events]
  (let [!seen (atom [])
        program (bp/make-program!
                 ((:bthreads exporting/feature) :g {:export {:max-rows 1000}})
                 {:subscribers
                  {:seen (fn [{:keys [type parts row-keys event]} _program]
                           (case type
                             :data-grid/export-requested
                             (swap! !seen conj [:export parts row-keys])
                             :pavlov.web.server/send-event
                             (swap! !seen into
                                    (map #(or (:value %) (:member %)) (:ops event)))
                             nil))}})]
    (doseq [event events]
      (bp/submit-event! program (assoc event :grid/id :g)))
    @(bp/stop! program)
    @!seen))

(def ^:private export {:type :data-grid/export-clicked})
(defn- ready [id]
  {:type :data-grid/export-ready :request/id id :url (str "/" id)})
(defn- total [n & {:as more}] (merge {:type :data-grid/total-changed :total n} more))

(deftest the-rows-in-view-are-exported
  (is (= [[:export {:filter 1} nil] "" "/1" "click"]
         (run (view/part-changed :g :filter 1 #{:rows}) (total 1000) export (ready 1)))))

(deftest only-the-selected-rows-are-exported
  (is (= [[:export {} [{:id 1}]] "" "/1" "click"]
         (run (total 5000)
              {:type :data-grid/selection-changed :row-keys [{:id 1}]}
              (assoc export :selected? true)
              (ready 1)))))

(defn- said [& events]
  (nth (apply run (concat events [export (ready 1)])) 1))

(deftest a-file-without-all-rows-says-so
  (is (= "The file has the first 1,000 of 1,001 rows" (said (total 1001))))
  (testing "or that it may"
    (doseq [events [[]
                    [(total nil)]
                    [(total 9 :group-by :region)]
                    ;; That total was of other rows.
                    [(total 9) (view/part-changed :g :filter 1 #{:rows})]]]
      (is (= "The file has at most 1,000 rows" (apply said events)))))
  (testing "until the view changes"
    (is (= "" (last (run (total 1001) export (ready 1)
                           (view/part-changed :g :page 2 #{:page})))))))

(deftest each-click-is-an-export
  (let [urls #(filter #{"/1" "/2"} %)]
    (is (= ["/1" "/2"] (urls (run (total 9) export (ready 1) export (ready 2)))))
    (testing "and one that comes before the first is ready takes its place"
      (is (= ["/2"] (urls (run (total 9) export export (ready 1) (ready 2))))))))
