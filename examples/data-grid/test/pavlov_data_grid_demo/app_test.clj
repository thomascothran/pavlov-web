(ns pavlov-data-grid-demo.app-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]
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

(deftest the-shop-is-complete
  (is (= {:orders 100000 :unknown_customers 0 :wrong_totals 0}
         (jdbc/execute-one! @data/datasource
                            ["select count(*) as orders,
                                     count(*) filter (where c.id is null) as unknown_customers,
                                     count(*) filter (where l.amount is distinct from o.total)
                                       as wrong_totals
                              from orders o
                              left join customers c on c.id = o.customer_id
                              full join (select order_id, sum(amount) as amount
                                         from order_details group by order_id) l
                                on l.order_id = o.id"])))
  (testing "users can choose each value that there is, and no other"
    (doseq [[options column table] [[data/countries "country" "customers"]
                                    [data/order-statuses "status" "orders"]
                                    [data/categories "category" "order_details"]]]
      (is (= (sort options)
             (map :v (jdbc/execute! @data/datasource
                                    [(str "select distinct " column " as v from " table
                                          " order by v")]
                                    {:builder-fn rs/as-unqualified-maps})))))))

(deftest each-page-has-its-own-grids-and-connection
  (let [{:keys [status body]} (response-for "/orders")]
    (is (= 200 status))
    (is (= ["orders" "order-lines"]
           (mapv second (re-seq #"<section[^>]* data-grid-id=\"([^\"]+)\"" body))))
    (is (str/includes? body "data-ws-path=\"/orders/ws/\""))
    (is (str/includes? body "data-theme=\"paper\"")))
  (is (str/includes? (:body (response-for "/")) "data-ws-path=\"/ws/\"")))

(deftest stylesheets-are-served
  (doseq [uri ["/css/data-grid.css" "/css/demo.css"]]
    (is (= 200 (:status (response-for uri))))))

(deftest websockets-refuse-other-websites
  (doseq [uri ["/ws/" "/orders/ws/"]]
    (testing uri
      (is (= 403 (:status (response-for uri {"origin" "https://other.example"
                                             "host" "localhost:5081"}))))
      (is (:ring.websocket/listener
           (response-for uri {"origin" "http://localhost:5081"
                              "host" "localhost:5081"}))))))
