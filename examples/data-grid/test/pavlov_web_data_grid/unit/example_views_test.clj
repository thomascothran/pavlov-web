(ns pavlov-web-data-grid.unit.example-views-test
  "Check that the example queries, views and data sources fit together."
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-web-data-grid.example-data-sources :as example-data-source]
            [pavlov-web-data-grid.example-queries :as example-query]
            [pavlov-web-data-grid.example-views :as example-view]))

(deftest examples-are-listed-under-their-own-names
  (doseq [[view-name view] example-view/all]
    (is (= view-name (:view/name view))))
  (doseq [[source-name source] example-data-source/all]
    (is (= source-name (:data-source/name source)))))

(deftest every-column-has-a-type-from-its-data-source
  (doseq [[view-name {:view/keys [data-source columns]}] example-view/all
          :let [types (:data-source/types (example-data-source/all data-source))]
          {:keys [name type can]} columns]
    (testing [view-name name]
      (is (contains? types type))
      (when (can :filter)
        (is (seq (get-in types [type :operators]))))
      (when (can :aggregate)
        (is (seq (get-in types [type :aggregates])))))))

(deftest every-example-query-uses-what-its-view-and-data-source-have
  (doseq [[query-name query] example-query/all
          :let [view (example-view/all (:query/name query))
                source (example-data-source/all (:view/data-source view))
                column (into {} (map (juxt :name identity)) (:view/columns view))
                type-of #(get-in source [:data-source/types (:type (column %))])]]
    (testing query-name
      (is (every? column (:query/columns query)))
      (is (every? #((:can (column (:column %))) :sort) (:query/sort query)))
      (is (every? #((:can (column (:column %))) :group) (:query/group-by query)))
      (doseq [[column-name [_ & conditions]] (:query/filters query)
              [op & values] conditions]
        (is (some #(= [op (count values)] ((juxt :op :arity) %))
                  (:operators (type-of column-name)))))
      (doseq [{:keys [op column]} (:query/aggregates query)]
        (is (some #(= op (:op %)) (:aggregates (type-of column)))))
      (is (<= (:query/page-size query) (:max (:view/page-size view)))))))

(deftest a-grid-opens-with-the-defaults-of-its-view
  (are [query view] (= [(:query/columns query) (:query/sort query) (:query/page-size query)]
                       [(mapv :name (remove #(= :optional (:visible %)) (:view/columns view)))
                        (:view/default-sort view)
                        (:default (:view/page-size view))])
    example-query/normal       example-view/tasks
    example-query/another-view example-view/projects))
