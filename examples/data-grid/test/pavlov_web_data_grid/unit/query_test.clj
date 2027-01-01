(ns pavlov-web-data-grid.unit.query-test
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-web-data-grid.example-data-sources :as example-data-sources]
            [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-views :as example-views]
            [pavlov-web-data-grid.query :as query]))

(defn problems
  [q]
  (let [view (example-views/all (:query/name q))]
    (query/query-problems (example-data-sources/all (:view/data-source view)) view q)))

(deftest a-grid-opens-with-the-defaults-of-its-view
  (is (= example-queries/normal (query/first-query example-views/tasks)))
  (is (= example-queries/another-view (query/first-query example-views/projects))))

(deftest example-queries-have-no-problems
  (doseq [[example-name q] example-queries/all]
    (testing example-name
      (is (empty? (problems q))))))

(deftest queries-that-ask-for-too-much
  (are [part value expected] (= expected (problems (assoc example-queries/normal part value)))
    :query/columns    [:title :password]
    [{:problem :unknown-column :column :password}]

    :query/columns    [:due]
    [{:problem :cannot-be-hidden :column :title}]

    :query/filters    {:password [:any-of [:= "x"]]}
    [{:problem :unknown-column :column :password}]

    :query/filters    {:title [:any-of [:>= "launch"]]}
    [{:problem :unknown-operator :column :title :op :>=}]

    :query/filters    {:due [:any-of [:between "2027-01-01"] [:blank]]}
    [{:problem :wrong-arity :column :due :op :between :arity 2}]

    :query/group-by   [{:column :title}]
    [{:problem :not-allowed :column :title :ability :group}]

    :query/aggregates [{:op :max :column :title}]
    [{:problem :not-allowed :column :title :ability :aggregate}]

    :query/aggregates [{:op :sum :column :due}]
    [{:problem :unknown-aggregate :column :due :op :sum}]

    :query/sort       [{:column :password :direction :asc}]
    [{:problem :unknown-column :column :password}]

    :query/page-size  500
    [{:problem :page-too-large :max 100}])

  (testing "every problem is listed"
    (is (= [{:problem :unknown-column :column :password}
            {:problem :page-too-large :max 100}]
           (problems (assoc example-queries/normal
                            :query/sort      [{:column :password :direction :asc}]
                            :query/page-size 500))))))
