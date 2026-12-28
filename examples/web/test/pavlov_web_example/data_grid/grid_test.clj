(ns pavlov-web-example.data-grid.grid-test
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [next.jdbc :as jdbc]
            [pavlov-web-example.data-grid.grid :as grid]
            [ring.websocket]))

(def ^:private config
  {:label "Things"
   :source {:table :things}
   :row-key [:id]
   :columns [{:id :id :label "ID"}
             {:id :thing :column :thing_name :label "Name"}]
   :page-size 50})

(defn- wait-for
  "Return the first true value of `f`, or nil after five seconds."
  [f]
  (loop [attempts 500]
    (or (f)
        (when (pos? attempts)
          (Thread/sleep 10)
          (recur (dec attempts))))))

(defn- with-datasource
  "Call `f` with a database of 120 things."
  [f]
  (with-open [connection (jdbc/get-connection {:jdbcUrl "jdbc:duckdb:"})]
    (jdbc/execute! connection
                   ["create table things as
                     select i::integer as id, 'thing ' || i as thing_name
                     from range(1, 121) as t(i)"])
    (f connection)))

(defn- values-set
  "What the DOM ops in `!payloads` set on `class` in the grid."
  [!payloads grid-id class]
  (let [selector (str "[data-grid-id=\"" (name grid-id) "\"] ." class)]
    (->> @!payloads
         (map edn/read-string)
         (mapcat :ops)
         (filter #(= [selector :set] ((juxt :selector :kind) %)))
         (mapv :value))))

(defn- ids-in
  "The first cell of each row in the HTML."
  [html]
  (mapv (comp parse-long second)
        (re-seq #"role=\"row\"><div[^>]*>(\d+)<" html)))

(defn- with-connected-page
  "Open one WebSocket on a page of `grids`, and call `f` with its listener and
  an atom of the payloads sent to it."
  [grids f]
  (let [!payloads (atom [])]
    (with-redefs [ring.websocket/send (fn [_websocket payload]
                                        (swap! !payloads conj payload))]
      (let [handler (grid/websocket-handler (grid/make-page {:grids grids}))
            listener (:ring.websocket/listener (handler {}))]
        ((:on-open listener) ::websocket)
        (try
          (f listener !payloads)
          (finally
            ((:on-close listener) ::websocket 1000 "")))))))

(deftest two-grids-load-over-one-websocket
  (with-datasource
    (fn [datasource]
      (let [make #(grid/make-grid (merge config %) {:datasource datasource})]
        (with-connected-page
          {:all (make {})
           :later (make {:source {:sql ["select * from things
                                         where id > ? and thing_name <> ? -- not all"
                                        100 "thing 105"]}})}
          (fn [_listener !payloads]
            (let [body #(first (values-set !payloads % "data-grid__body"))]
              (is (wait-for #(and (body :all) (body :later))))
              (testing "a table shows its first page, in the order of its key"
                (is (= (range 1 51) (ids-in (body :all))))
                (is (str/includes? (body :all) "thing 50<")))
              (testing "a query keeps its own parameters"
                (is (= (remove #{105} (range 101 121)) (ids-in (body :later)))))
              (is (= [[""] [""]]
                     (mapv #(values-set !payloads % "data-grid__status")
                           [:all :later]))))))))))

(deftest a-failed-query-shows-a-message-without-details
  (with-datasource
    (fn [datasource]
      (let [make #(grid/make-grid (merge config %) {:datasource datasource})
            log (java.io.StringWriter.)]
        ;; The query runs on another thread, which sees only the root binding.
        (with-redefs [*err* log]
          (with-connected-page
            {:works (make {})
             :broken (make {:source {:table :no_such_table}})}
            (fn [_listener !payloads]
              (is (wait-for #(and (seq (values-set !payloads :works "data-grid__body"))
                                  (seq (values-set !payloads :broken "data-grid__status")))))
              (is (= ["Could not load the rows"]
                     (values-set !payloads :broken "data-grid__status")))
              (is (not-any? #(str/includes? % "no_such_table") @!payloads)))))))))

(deftest an-empty-grid-says-so
  (with-datasource
    (fn [datasource]
      (with-connected-page
        {:none (grid/make-grid (assoc config :source {:sql ["select * from things where false"]})
                               {:datasource datasource})}
        (fn [_listener !payloads]
          (is (wait-for #(seq (values-set !payloads :none "data-grid__status"))))
          (is (= ["No rows"] (values-set !payloads :none "data-grid__status"))))))))

(deftest markup-in-data-is-text
  (with-datasource
    (fn [datasource]
      (with-connected-page
        {:hostile (grid/make-grid
                   (assoc config :source {:sql ["select 1 as id, ? as thing_name"
                                                "<img src=x onerror=alert(1)>"]})
                   {:datasource datasource})}
        (fn [_listener !payloads]
          (let [body #(first (values-set !payloads :hostile "data-grid__body"))]
            (is (wait-for body))
            (is (str/includes? (body) "&lt;img"))
            (is (not (str/includes? (body) "<img")))))))))

(deftest messages-from-the-browser-are-dropped
  (with-datasource
    (fn [datasource]
      (with-connected-page
        {:all (grid/make-grid config {:datasource datasource})}
        (fn [listener !payloads]
          (is (wait-for #(= 1 (count @!payloads))))
          (doseq [message [{:type :data-grid/query-requested
                            :grid/id :all
                            :request/id 1}
                           {:type :pavlov.web.server/send-event
                            :event {:type :pavlov.web.dom/op}}
                           {:type :x :terminal true}
                           nil]]
            ((:on-message listener) ::websocket (pr-str message)))
          (Thread/sleep 200)
          (is (= 1 (count @!payloads))))))))
