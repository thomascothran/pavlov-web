(ns pavlov-web-data-grid.unit.first-load-test
  "The first load, from `:grid/send` to the DOM ops. The browser's and the server's
  bthreads run in one bprogram, so they see each other's events without a transport. The
  test stands in for the user and the database."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-web-data-grid.client :as client]
            [pavlov-web-data-grid.example-data-sources :as example-data-sources]
            [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-results :as example-results]
            [pavlov-web-data-grid.example-views :as example-views]
            [pavlov-web-data-grid.query :as query]
            [pavlov-web-data-grid.schema :as schema]
            [pavlov-web-data-grid.server :as server]
            [pavlov-web-data-grid.table :as table]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]))

(def server-bthreads
  {:views        example-views/all
   :data-sources example-data-sources/all
   :draw         table/draw})

(defn run
  "Run the bthreads until nothing more can happen. Return the events, in order."
  [& bthreads]
  (let [events (atom [])]
    @(bp/execute! (apply merge bthreads)
                  {:subscribers {:record (fn [event _] (swap! events conj event) nil)}})
    (vec (remove (comp #{:pavlov/deadlock} :type) @events))))

(defn of-type
  [event-type events]
  (filter (comp #{event-type} :type) events))

(deftest the-first-load
  (let [events (run (client/make-bthreads "my-tasks" (query/first-query example-views/tasks))
                    (server/make-bthreads server-bthreads)
                    {:user
                     (b/scenario
                      [{:request #{{:type :grid/send :grid/id "my-tasks"}}}])

                     :database
                     (b/scenario
                      [{:wait-on #{:grid/run-query!}}
                       {:request #{{:type       :grid/query-succeeded
                                    :grid/id    "my-tasks"
                                    :request-id 1
                                    :result     example-results/normal}}}])})
        [_send submitted run-query _succeeded drawn dom-ops] events]

    (is (= [:grid/send
            :grid/query-submitted
            :grid/run-query!
            :grid/query-succeeded
            :grid/drawn
            :pavlov.web.dom/ops]
           (map :type events)))

    (testing "the browser submits the page's first query"
      (is (= {:type       :grid/query-submitted
              :grid/id    "my-tasks"
              :request-id 1
              :query      example-queries/normal}
             submitted)))

    (testing "the backend gets the query and its view"
      (is (= {:type       :grid/run-query!
              :grid/id    "my-tasks"
              :request-id 1
              :view       example-views/tasks
              :query      example-queries/normal}
             run-query)))

    (testing "the server draws the rows"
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
             (:ops drawn))))

    (testing "the browser applies what the server drew"
      (is (= (:ops drawn) (:ops dom-ops))))

    (testing "every grid event matches its schema"
      (doseq [event (butlast events)]
        (is ((schema/make-validator (schema/events (:type event))) event)
            (:type event))))))

(deftest two-grids-on-one-page
  (let [events (run (client/make-bthreads "my-tasks" example-queries/normal)
                    (client/make-bthreads "all-projects" example-queries/another-view)
                    (server/make-bthreads server-bthreads)
                    {:user
                     (b/with-priority
                      ;; Clicks wait until the bthreads have nothing left to do.
                      bp/external-priority
                      (b/scenario
                       [{:request #{{:type :grid/send :grid/id "my-tasks"}}}
                        {:request #{{:type :grid/send :grid/id "all-projects"}}}]))

                     ;; The projects are faster. Both grids are on request 1, so only
                     ;; the grid's ID tells the answers apart.
                     :database
                     (b/scenario
                      [{:wait-where {:grid/run-query! {:grid/id "my-tasks"}}}
                       {:wait-where {:grid/run-query! {:grid/id "all-projects"}}}
                       {:request #{{:type       :grid/query-succeeded
                                    :grid/id    "all-projects"
                                    :request-id 1
                                    :result     example-results/another-view}}}
                       {:wait-where {:grid/drawn {:grid/id "all-projects"}}}
                       {:request #{{:type       :grid/query-succeeded
                                    :grid/id    "my-tasks"
                                    :request-id 1
                                    :result     example-results/normal}}}])})
        [projects tasks :as dom-ops] (mapcat :ops (of-type :pavlov.web.dom/ops events))]
    (is (= 2 (count dom-ops)))
    (is (= "#all-projects .rows" (:selector projects)))
    (is (re-find #"Ana" (:value projects)))
    (is (= "#my-tasks .rows" (:selector tasks)))
    (is (re-find #"Write copy" (:value tasks)))))

(deftest an-old-answer-is-ignored
  (let [drawn  (fn [request-id text]
                 {:type       :grid/drawn
                  :grid/id    "my-tasks"
                  :request-id request-id
                  :ops        [{:selector "#my-tasks .rows" :kind :set
                                :member   "textContent" :value text}]})
        events (run (client/make-bthreads "my-tasks" example-queries/normal)
                    {:user-and-server
                     (b/scenario
                      [{:request #{{:type :grid/send :grid/id "my-tasks"}}}
                       {:wait-where {:grid/query-submitted {:request-id 1}}}
                       {:request #{{:type :grid/send :grid/id "my-tasks"}}}
                       {:wait-where {:grid/query-submitted {:request-id 2}}}
                       {:request #{(drawn 2 "new")}}
                       {:request #{(drawn 1 "old")}}])})]
    (is (= 2 (count (of-type :grid/drawn events))))
    (is (= ["new"]
           (map :value (mapcat :ops (of-type :pavlov.web.dom/ops events)))))))

(deftest a-query-with-problems-does-not-reach-the-backend
  (let [events (run (client/make-bthreads
                     "my-tasks"
                     (assoc example-queries/normal :query/columns [:title :password]))
                    (server/make-bthreads server-bthreads)
                    {:user
                     (b/scenario
                      [{:request #{{:type :grid/send :grid/id "my-tasks"}}}])})]
    (is (= [:grid/send :grid/query-submitted :grid/query-rejected]
           (map :type events)))
    (is (= {:type       :grid/query-rejected
            :grid/id    "my-tasks"
            :request-id 1
            :problems   [{:problem :unknown-column :column :password}]}
           (last events)))))
