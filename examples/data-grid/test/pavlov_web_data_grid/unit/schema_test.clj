(ns pavlov-web-data-grid.unit.schema-test
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-web-data-grid.example-queries :as example]
            [pavlov-web-data-grid.grids :refer [grids]]
            [pavlov-web-data-grid.schema :as schema]))

(def conform (schema/make-query-conformer grids))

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

(deftest invalid-parts-are-rejected
  (are [part value] (nil? (conform (from-squint (assoc example/normal part value))))
    ;; No such grid, or a grid that does not have these columns
    :query/name       :invoices
    :query/name       :projects
    :query/name       nil

    ;; No such column, a column twice, and no title, which cannot be hidden
    :query/columns    [:title :password]
    :query/columns    [:title :due :due]
    :query/columns    [:due]
    :query/columns    []

    :query/search     nil

    ;; No such column
    :query/filters    {:password [:any-of [:= "x"]]}
    ;; No conditions, and neither `:any-of` nor `:all-of`
    :query/filters    {:status [:any-of]}
    :query/filters    {:status [[:= "open"]]}
    ;; An operator that text does not have, and one that does not exist
    :query/filters    {:status [:any-of [:>= "open"]]}
    :query/filters    {:status [:any-of [:drop-table "open"]]}
    ;; Values of the wrong type, and a date that does not exist
    :query/filters    {:status [:any-of [:= 1]]}
    :query/filters    {:estimate [:any-of [:= "5"]]}
    :query/filters    {:due [:any-of [:= "tomorrow"]]}
    :query/filters    {:due [:any-of [:= "2027-02-30"]]}
    ;; Nesting
    :query/filters    {:status [:any-of [:all-of [:= "open"]]]}

    ;; A column that cannot be grouped, and one that is grouped twice
    :query/group-by   [{:column :title}]
    :query/group-by   [{:column :status} {:column :status}]

    ;; Dates have no sum, and text has no aggregates
    :query/aggregates [{:op :sum :column :due}]
    :query/aggregates [{:op :max :column :title}]

    ;; The query has no groupings, so nothing can be collapsed
    :query/collapsed  [["Website redesign"]]
    :query/collapsed  [[]]

    :query/sort       [{:column :due}]
    :query/sort       [{:column :due :direction :sideways}]
    :query/sort       [{:column :due :direction :asc} {:column :due :direction :desc}]

    :query/page       0
    :query/page       "1"
    :query/page-size  0
    :query/page-size  1000000

    ;; No such key
    :query/table      "users"))

(deftest a-query-needs-every-key
  (doseq [part (keys example/normal)]
    (testing part
      (is (nil? (conform (dissoc example/normal part)))))))

(deftest a-grid-without-aggregates-accepts-none
  (is (= example/another-view (conform example/another-view)))
  (is (nil? (conform (assoc example/another-view
                            :query/aggregates [{:op :max :column :owner}])))))

(deftest a-group-of-rows-with-no-value-can-be-collapsed
  (let [query (assoc example/grouped-by-two-columns
                     :query/collapsed [["Website redesign" nil]])]
    (is (= query (conform query)))))

(deftest messages-that-are-not-queries-are-rejected
  (are [message] (nil? (conform message))
    nil
    "tasks"
    42
    []
    {}))
