(ns pavlov-web-data-grid.unit.table-test
  (:require [clojure.test :refer [deftest is]]
            [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-views :as example-views]
            [pavlov-web-data-grid.table :as table]))

(deftest text-from-the-database-cannot-add-html
  (let [[op] (table/draw {:grid/id "my-tasks"
                          :view    example-views/tasks
                          :query   example-queries/normal
                          :result  {:result/rows  [{:title "<script>alert(1)</script>"}]
                                    :result/more? false}})]
    (is (re-find #"<td>&lt;script&gt;alert\(1\)" (:value op)))))
