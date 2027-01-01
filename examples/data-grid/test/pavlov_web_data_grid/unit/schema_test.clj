(ns pavlov-web-data-grid.unit.schema-test
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-web-data-grid.example-queries :as example]
            [pavlov-web-data-grid.example-results :as example-result]
            [pavlov-web-data-grid.schema :as schema]))

(def conform (schema/make-conformer schema/query))
(def valid-result? (schema/make-validator schema/result))

(defn from-squint
  "What the server reads when a Squint client sends `x`. Keywords become strings,
  except for the keys of maps."
  [x]
  (cond
    (map? x)     (update-vals x from-squint)
    (vector? x)  (mapv from-squint x)
    (keyword? x) (name x)
    :else        x))

(deftest every-example-query-is-valid
  (doseq [[example-name query] example/all]
    (testing example-name
      (is (= query (conform query)))
      (is (= query (conform (from-squint query)))
          "as Squint sends it"))))

(deftest squint-strings-become-keywords
  (is (= {:query/name       :tasks
          :query/columns    [:title :due]
          :query/search     ""
          :query/filters    {:status [:any-of [:= "open"]]}
          :query/group-by   [{:column :project}]
          :query/aggregates [{:op :max :column :due}]
          :query/collapsed  [["Website redesign"]]
          :query/sort       [{:column :due :direction :asc}]
          :query/page       1
          :query/page-size  25}
         (conform
          {:query/name       "tasks"
           :query/columns    ["title" "due"]
           :query/search     ""
           :query/filters    {:status ["any-of" ["=" "open"]]}
           :query/group-by   [{:column "project"}]
           :query/aggregates [{:op "max" :column "due"}]
           :query/collapsed  [["Website redesign"]]
           :query/sort       [{:column "due" :direction "asc"}]
           :query/page       1
           :query/page-size  25}))))

(deftest backends-can-add-their-own-operators-aggregates-and-options
  (are [part value] (let [query (assoc example/normal part value)]
                      (= query (conform (from-squint query))))
    :query/name       :invoices
    :query/columns    [:title :priority]
    :query/filters    {:title [:any-of [:contains "launch"]]}
    :query/filters    {:due [:any-of [:between "2027-01-01" "2027-02-01"] [:blank]]}
    :query/aggregates [{:op :median :column :estimate}]
    :query/aggregates [{:op :percentile :column :estimate :percent 95}]
    :query/group-by   [{:column :estimate :bucket-size 10}]))

(deftest a-group-of-rows-with-no-value-can-be-collapsed
  (let [query (assoc example/grouped-by-two-columns
                     :query/collapsed [["Website redesign" nil]])]
    (is (= query (conform (from-squint query))))))

(deftest parts-with-the-wrong-shape-are-rejected
  (are [part value] (nil? (conform (from-squint (assoc example/normal part value))))
    :query/name       nil
    :query/columns    :title
    :query/columns    [1]
    :query/search     nil
    ;; No conditions, neither `:any-of` nor `:all-of`, and no operator
    :query/filters    {:status [:any-of]}
    :query/filters    {:status [[:= "open"]]}
    :query/filters    {:status [:any-of []]}
    :query/group-by   [:project]
    :query/aggregates [{:column :due}]
    :query/collapsed  ["Website redesign"]
    :query/sort       [{:column :due}]
    :query/sort       [{:column :due :direction :sideways}]
    :query/page       0
    :query/page       "1"
    :query/page-size  0))

(deftest a-query-needs-every-key
  (doseq [part (keys example/normal)]
    (testing part
      (is (nil? (conform (dissoc example/normal part)))))))

(deftest messages-that-are-not-queries-are-rejected
  (are [message] (nil? (conform message))
    nil
    "tasks"
    42
    []
    {}))

(deftest every-example-result-is-valid
  (doseq [[example-name result] example-result/all]
    (testing example-name
      (is (valid-result? result)))))

(deftest every-example-result-answers-its-query
  (doseq [[example-name result] example-result/all
          :let [{:query/keys [columns group-by aggregates page page-size]} (example/all example-name)
                {:result/keys [rows more? total]} result
                group-columns (map :column group-by)
                paths (for [row rows
                            depth (range (inc (count group-by)))]
                        (mapv row (take depth group-columns)))]]
    (testing example-name
      (is (<= (count rows) page-size))
      (when total
        (is (= more? (< (* page page-size) total))))
      (is (every? #(= (set (concat columns group-columns))
                      (set (keys %)))
                  rows))
      (is (= (if (seq aggregates) (set paths) #{})
             (set (map first (:result/aggregates result))))
          "aggregates for each group on the page")
      (is (every? #(= (count aggregates) (count (second %)))
                  (:result/aggregates result))
          "a value for each aggregate in the query"))))

(deftest results-with-the-wrong-shape-are-invalid
  (are [part value] (not (valid-result? (assoc example-result/normal part value)))
    :result/rows       nil
    ;; String keys, as Elasticsearch sends them
    :result/rows       [{"title" "Write copy"}]
    :result/more?      nil
    :result/total      -1
    :result/total      nil
    :result/estimated-total -1
    ;; A map, a path that is not a vector, and a path with no values
    :result/aggregates {["Website redesign"] [30]}
    :result/aggregates [["Website redesign" [30]]]
    :result/aggregates [[["Website redesign"]]]))

(deftest only-the-totals-are-optional
  (doseq [part [:result/rows :result/more? :result/aggregates]]
    (testing part
      (is (not (valid-result? (dissoc example-result/normal part)))))))
