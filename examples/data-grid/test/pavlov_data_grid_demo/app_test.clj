(ns pavlov-data-grid-demo.app-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [next.jdbc :as jdbc]
            [pavlov-data-grid-demo.data :as data]
            [pavlov-data-grid-demo.app :as app]))

(defn- response-for
  ([uri] (response-for uri {}))
  ([uri headers]
   ((app/make-handler {}) {:request-method :get :uri uri :headers headers})))

(deftest demo-data-is-complete
  (is (= {:rows data/row-count :nodes data/row-count :regions 6 :statuses 3}
         (jdbc/execute-one! @data/datasource
                            ["select count(*) as rows,
                                     count(distinct node) as nodes,
                                     count(distinct region) as regions,
                                     count(distinct status) as statuses
                              from telemetry"]))))

(deftest page-has-two-empty-grids-and-the-bundle
  (let [{:keys [status body]} (response-for "/")]
    (is (= 200 status))
    (is (= ["telemetry" "critical-nodes"]
           (mapv second (re-seq #"<section[^>]* data-grid-id=\"([^\"]+)\"" body))))
    (is (str/includes? body "Last seen"))
    (is (not (str/includes? body "SYNTH-")))
    (is (str/includes? body "/js/main.js"))))

(deftest stylesheets-are-served
  (doseq [uri ["/css/data-grid.css" "/css/demo.css"]]
    (is (= 200 (:status (response-for uri))))))

(deftest websocket-refuses-other-websites
  (is (= 403 (:status (response-for "/ws/" {"origin" "https://other.example"
                                                      "host" "localhost:5081"}))))
  (is (:ring.websocket/listener
       (response-for "/ws/" {"origin" "http://localhost:5081"
                                       "host" "localhost:5081"}))))
