(ns pavlov-web-example.data-grid-demo.routes-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [next.jdbc :as jdbc]
            [pavlov-web-example.data-grid-demo.data :as data]
            [pavlov-web-example.server :as server]))

(defn- response-for
  ([uri] (response-for uri {}))
  ([uri headers]
   ((server/app-handler) {:request-method :get :uri uri :headers headers})))

(deftest demo-data-is-complete
  (is (= {:rows data/row-count :nodes data/row-count :regions 6 :statuses 3}
         (jdbc/execute-one! @data/datasource
                            ["select count(*) as rows,
                                     count(distinct node) as nodes,
                                     count(distinct region) as regions,
                                     count(distinct status) as statuses
                              from telemetry"]))))

(deftest page-has-two-empty-grids-and-its-compilers-bundle
  (doseq [[uri bundle] {"/data-grid" "/js/main.js"
                        "/data-grid-squint" "/js-squint/main.js"}]
    (let [{:keys [status body]} (response-for uri)]
      (is (= 200 status))
      (is (= ["telemetry" "critical-nodes"]
             (mapv second (re-seq #"data-grid-id=\"([^\"]+)\"" body))))
      (is (str/includes? body "Last seen"))
      (is (not (str/includes? body "SYNTH-")))
      (is (str/includes? body bundle)))))

(deftest stylesheets-are-served
  (doseq [uri ["/css/data-grid.css" "/css/data-grid-demo.css"]]
    (is (= 200 (:status (response-for uri))))))

(deftest websocket-refuses-other-websites
  (is (= 403 (:status (response-for "/data-grid/ws/" {"origin" "https://other.example"
                                                      "host" "localhost:5080"}))))
  (is (:ring.websocket/listener
       (response-for "/data-grid/ws/" {"origin" "http://localhost:5080"
                                       "host" "localhost:5080"}))))
