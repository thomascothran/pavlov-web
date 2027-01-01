(ns pavlov-web-data-grid.unit.schema-test
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-web-data-grid.example-data-sources :as example-data-sources]
            [pavlov-web-data-grid.example-events :as example-events]
            [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-results :as example-results]
            [pavlov-web-data-grid.example-views :as example-views]
            [pavlov-web-data-grid.schema :as schema]))

(defn from-squint
  "What the server reads when a Squint client sends `x`. Keywords become strings,
  except for the keys of maps."
  [x]
  (cond
    (map? x)     (update-vals x from-squint)
    (vector? x)  (mapv from-squint x)
    (keyword? x) (subs (str x) 1)
    :else        x))

(deftest every-example-matches-its-schema
  (are [schema examples] (let [valid? (schema/make-validator schema)]
                           (= [] (remove (comp valid? val) examples)))
    schema/query       example-queries/all
    schema/result      example-results/all
    schema/view        example-views/all
    schema/data-source example-data-sources/all))

(deftest every-event-has-an-example-that-matches-its-schema
  (is (= (set (keys schema/events))
         (set (map :type example-events/all))))
  (doseq [{:keys [type] :as event} example-events/all]
    (testing type
      (is ((schema/make-validator (schema/events type)) event)))))

(deftest queries-from-squint-get-their-keywords-back
  (let [conform (schema/make-conformer schema/query)]
    (doseq [[example-name query] example-queries/all]
      (testing example-name
        (is (= query (conform (from-squint query))))))))

(deftest a-submitted-query-from-squint-gets-its-keywords-back
  (let [conform (schema/make-conformer (schema/events :grid/query-submitted))]
    (is (= example-events/query-submitted
           (conform (from-squint example-events/query-submitted))))))
