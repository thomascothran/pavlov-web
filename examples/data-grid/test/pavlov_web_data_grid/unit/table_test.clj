(ns pavlov-web-data-grid.unit.table-test
  (:require [clojure.test :refer [deftest is]]
            [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-results :as example-results]
            [pavlov-web-data-grid.example-views :as example-views]
            [pavlov-web-data-grid.table :as table]))

(defn draw
  [result]
  (table/draw {:grid/id "my-tasks"
               :view    example-views/tasks
               :query   example-queries/normal
               :result  result}))

(deftest the-rows-go-in-the-grid-with-this-id
  (is (= [{:selector "#my-tasks .rows"
           :kind     :set
           :member   "innerHTML"
           :value
           (str "<table>"
                "<thead><tr><th scope=\"col\">Title</th><th scope=\"col\">Project</th>"
                "<th scope=\"col\">Status</th><th scope=\"col\">Due</th></tr></thead>"
                "<tbody>"
                "<tr><td>Write copy</td><td>Website redesign</td>"
                "<td>open</td><td>2027-01-15</td></tr>"
                "<tr><td>Choose a host</td><td>Website redesign</td>"
                "<td>done</td><td>2027-02-10</td></tr>"
                "<tr><td>Fix login</td><td>Mobile app</td>"
                "<td>open</td><td></td></tr>"
                "</tbody></table>")}]
         (draw example-results/normal))))

(deftest text-from-the-database-cannot-add-html
  (let [[op] (draw {:result/rows  [{:title "<script>alert(1)</script>"}]
                    :result/more? false})]
    (is (re-find #"<td>&lt;script&gt;alert\(1\)" (:value op)))))
