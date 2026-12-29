(ns pavlov-data-grid.grid-test
  "Grids from the config to the DOM ops, over a real database."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.browser :as browser]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.features.counting :as counting]
            [pavlov-data-grid.features.paging :as paging]
            [pavlov-data-grid.grid :as grid]))

(def ^:private config
  {:label "Things"
   :source {:table :things}
   :row-key [:id]
   :columns [{:id :id :label "ID"}
             {:id :thing :column :thing_name :label "Name"}]})

(defn- make-grid
  ([datasource changes] (make-grid datasource changes {}))
  ([datasource changes options]
   (grid/make-grid (merge config changes)
                   (assoc options :datasource datasource))))

(defn- capture-log
  "Call `f`, and return what is written to the log."
  [f]
  (let [log (java.io.StringWriter.)]
    ;; Queries run on another thread, which sees only the root binding.
    (with-redefs [*err* log]
      (f))
    (str log)))

(deftest two-grids-load-over-one-websocket
  (databases/with-each
    (fn [datasource]
      (browser/with-page
        {:all (make-grid datasource {})
         :later (make-grid datasource
                           {:source {:sql ["select * from things
                                            where id > ? and thing_name <> ? -- not all"
                                           100 "thing 105"]}})}
        (fn [browser]
          (browser/wait-until-loaded browser :all :later)
          (testing "a table shows its first page, in the order of its key"
            (is (= (range 1 51) (browser/ids browser :all)))
            (is (str/includes? (browser/body browser :all) "thing 50<")))
          (testing "a query keeps its own parameters"
            (is (= (remove #{105} (range 101 121)) (browser/ids browser :later))))
          (is (= ["" ""] (map #(browser/status browser %) [:all :later])))
          (is (= ["120 rows" "19 rows"]
                 (map #(browser/total browser %) [:all :later]))))))))

(deftest every-row-is-on-exactly-one-page
  (databases/with-each
    (fn [datasource]
      (doseq [page-size [7 50 60 119 120 121]
              counted [:exact :none]
              :let [grid (make-grid datasource {:page-size page-size :count counted})
                    ;; Without a count, no total ever shows.
                    total (when (= :exact counted) "120 rows")]]
        (testing (str page-size " rows to a page, count " counted)
          (browser/with-page {:all grid}
            (fn [browser]
              (loop [number 1
                     ids []]
                ;; The pager shows its page before the rows are there.
                (is (browser/wait-for
                     #(= [(str number) "" total (inc (count ids))]
                         [(browser/page-number browser :all)
                          (browser/status browser :all)
                          (browser/total browser :all)
                          (first (browser/ids browser :all))])))
                (let [ids (into ids (browser/ids browser :all))]
                  (if (browser/click! browser :all "data-grid__next-page")
                    (recur (inc number) ids)
                    (is (= (range 1 121) ids))))))))))))

(deftest paging-goes-to-any-page
  (databases/with-each
    (fn [datasource]
      (browser/with-page
        {:all (make-grid datasource {})
         :other (make-grid datasource {})}
        (fn [browser]
          (browser/wait-until-loaded browser :all :other)
          (let [shows (fn [number ids]
                        (is (browser/wait-for
                             #(and (= ids (browser/ids browser :all))
                                   (= number (browser/page-number browser :all))))
                            (pr-str number)))]
            (browser/click! browser :all "data-grid__last-page")
            (shows "3" (range 101 121))
            (is (not (browser/property browser :all "data-grid__next-page"
                                       "pavlov-on-click")))
            (browser/click! browser :all "data-grid__previous-page")
            (shows "2" (range 51 101))
            (testing "a number past the end gives the last page"
              (browser/enter! browser :all :data-grid/page-requested "999")
              (shows "3" (range 101 121)))
            (testing "a larger page keeps the first row in view"
              (browser/enter! browser :all :data-grid/page-size-changed "25")
              (shows "5" (range 101 121))
              (browser/enter! browser :all :data-grid/page-size-changed "100")
              (shows "2" (range 101 121)))
            (browser/click! browser :all "data-grid__first-page")
            (shows "1" (range 1 101)))
          (testing "the other grid stays where it was"
            (is (= (range 1 51) (browser/ids browser :other)))
            (is (= "1" (browser/page-number browser :other)))))))))

(deftest a-scope-limits-every-query
  (databases/with-each
    (fn [datasource]
      (let [grids {:mine (make-grid datasource {:page-size 5}
                                    {:scope (fn [{:keys [last-id]}]
                                              (when last-id [:<= :id last-id]))})}]
        (browser/with-page grids {:request {:last-id 7}}
          (fn [browser]
            (browser/wait-until-loaded browser :mine)
            (is (= "7 rows" (browser/total browser :mine)))
            (is (= (range 1 6) (browser/ids browser :mine)))
            (browser/click! browser :mine "data-grid__last-page")
            (is (browser/wait-for #(= [6 7] (browser/ids browser :mine))))))
        (browser/with-page grids {}
          (fn [browser]
            (browser/wait-until-loaded browser :mine)
            (is (= "120 rows" (browser/total browser :mine)))))))))

(deftest a-grid-works-without-any-one-feature
  (databases/with-each
    (fn [datasource]
      (doseq [[features expected]
              (into {[] nil
                     [counting/feature] "120 rows"
                     [paging/feature] nil}
                    (for [{:keys [id]} grid/default-features]
                      [(filterv #(not= id (:id %)) grid/default-features)
                       (when (not= :counting id) "120 rows")]))
              :let [has? (set (map :id features))
                    ;; Without its feature, a key is an error.
                    changes (cond-> {}
                              (has? :selection) (assoc :selection {})
                              (has? :exporting) (assoc :export {}))]]
        (browser/with-page {:all (make-grid datasource changes {:features features})}
          (fn [browser]
            (is (browser/wait-for #(and (= "" (browser/status browser :all))
                                        (= expected (browser/total browser :all)))))
            (is (= (range 1 51) (browser/ids browser :all)))
            (when (has? :exporting)
              (browser/send! browser {:type "data-grid/export-clicked" :grid/id "all"})
              (is (browser/wait-for
                   #(browser/property browser :all "data-grid__download" "href"))))))))))

(deftest a-failed-query-shows-a-message-without-details
  (databases/with-each
    (fn [datasource]
      (let [grids {:works (make-grid datasource {})
                   ;; It has the right columns, and fails when it runs.
                   :broken (make-grid datasource
                                      {:source {:sql ["select id, cast(thing_name as integer)
                                                       as thing_name from things"]}})}
            log (capture-log
                 (fn []
                   (browser/with-page grids
                     (fn [browser]
                       (browser/wait-until-loaded browser :works :broken)
                       (is (= "" (browser/status browser :works)))
                       (is (= "Could not load the rows" (browser/status browser :broken)))
                       (is (= ["shown" "failed"]
                              (map #(browser/state browser %) [:works :broken])))
                       (is (not-any? #(str/includes? % "thing_name")
                                     @(:!payloads browser)))))))]
        (is (str/includes? log "query failed grid=:broken"))))))

(deftest an-empty-grid-says-so
  (databases/with-each
    (fn [datasource]
      (browser/with-page
        {:none (make-grid datasource
                          {:source {:sql ["select * from things where 1 = 0"]}})}
        (fn [browser]
          (browser/wait-until-loaded browser :none)
          (is (= "No rows" (browser/status browser :none)))
          (is (= "empty" (browser/state browser :none)))
          (is (= "0 rows" (browser/total browser :none)))
          (is (= "of 1" (browser/property browser :none "data-grid__page-count"
                                          "textContent"))))))))

(deftest a-grid-has-the-classes-of-its-config
  (databases/with-each
    (fn [datasource]
      (let [grid (make-grid datasource
                            {:class "is-mine"
                             :columns [{:id :id :label "ID" :class "is-key"}
                                       {:id :thing :column :thing_name :label "Name"}]})
            html (chassis/html (grid/shell (grid/make-page {:grids {:all grid}}) :all))]
        (is (str/includes? html "<section class=\"data-grid is-mine\""))
        (testing "and numbers line up on the right"
          (is (str/includes? html "class=\"data-grid__heading is-number is-key\""))
          (browser/with-page {:all grid}
            (fn [browser]
              (browser/wait-until-loaded browser :all)
              (is (str/includes? (browser/body browser :all)
                                 (str "<div class=\"data-grid__cell is-number is-key\""
                                      " role=\"gridcell\" aria-colindex=\"1\"" " tabindex=\"-1\">1</div>"
                                      "<div class=\"data-grid__cell\"")))
              (is (nil? (re-find #"is-number[^>]*>thing" (browser/body browser :all)))))))))))

(deftest markup-in-data-is-text
  (databases/with-each
    (fn [datasource]
      (browser/with-page
        {:hostile (make-grid datasource
                             {:source {:sql ["select 1 as id, cast(? as varchar) as thing_name"
                                             "<img src=x onerror=alert(1)>"]}})}
        (fn [browser]
          (browser/wait-until-loaded browser :hostile)
          (is (str/includes? (browser/body browser :hostile) "&lt;img"))
          (is (not (str/includes? (browser/body browser :hostile) "<img"))))))))

(def ^:private slow-source
  "Far more work than a test has time for, in very little memory."
  {:sql ["select count(*) as id, 'x' as thing_name
          from things a, things b, things c, things d, things e
          where a.id + b.id + c.id + d.id + e.id > 3"]})

(defn- busy-threads
  "The number of threads with a query that is running."
  []
  (count (for [[^Thread thread stack] (Thread/getAllStackTraces)
               :when (and (= "data-grid-query" (.getName thread))
                          (some #(re-find #"^org\.(duckdb|postgresql)\."
                                          (.getClassName ^StackTraceElement %))
                                stack))]
           thread)))

(deftest a-slow-query-stops-and-can-be-tried-again
  (databases/with-each
    (fn [datasource]
      (let [log (capture-log
                 #(browser/with-page
                    {:slow (make-grid datasource {:source slow-source
                                                  :timeout-seconds 1})}
                    (fn [browser]
                      (let [failed? (fn []
                                      (and (= "The database took too long"
                                              (browser/status browser :slow))
                                           (= "Total unknown"
                                              (browser/total browser :slow))
                                           (false? (browser/property
                                                    browser :slow
                                                    "data-grid__retry" "hidden"))))]
                        (is (browser/wait-for failed?))
                        (browser/send! browser {:type "data-grid/retry-requested"
                                                :grid/id "slow"})
                        (is (browser/wait-for
                             (fn [] (= "Loading" (browser/status browser :slow)))))
                        (is (true? (browser/property browser :slow
                                                     "data-grid__retry" "hidden")))
                        (is (browser/wait-for failed?))))))]
        (is (str/includes? log "query failed grid=:slow"))
        (is (browser/wait-for #(zero? (busy-threads))))))))

(deftest queries-that-nobody-waits-for-are-cancelled
  (databases/with-each
    (fn [datasource]
      (let [log (capture-log
                 (fn []
                   (browser/with-page
                     {:slow (make-grid datasource {:source slow-source
                                                   :timeout-seconds 60})}
                     (fn [browser]
                       (testing "by a newer one"
                         (dotimes [_ 3]
                           (is (browser/wait-for #(= 2 (busy-threads))))
                           (browser/send! browser {:type "data-grid/retry-requested"
                                                   :grid/id "slow"}))
                         (Thread/sleep 300)
                         (is (browser/wait-for #(= 2 (busy-threads)))))))
                   (testing "by the browser leaving"
                     (is (browser/wait-for #(zero? (busy-threads)))))))]
        (testing "which is not a failure"
          (is (= "" log)))))))

(deftest only-allowed-messages-reach-the-program
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {})}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [before (count @(:!payloads browser))]
            (doseq [message [{:type :data-grid/query-requested
                              :grid/id :all :purpose :rows :request/id 1}
                             {:type :data-grid/part-changed
                              :grid/id :all :part :page
                              :value {:number 1 :size 1000000} :affects #{:page}}
                             {:type :data-grid/page-requested :grid/id :other :value 2}
                             {:type :data-grid/page-size-changed :grid/id :all :value 51}
                             {:type :data-grid/page-requested :grid/id :all :value "x"}
                             {:type :pavlov.web.server/send-event
                              :event {:type :pavlov.web.dom/op}}
                             {:type "data-grid.client/message" :event "{:type"}
                             {:type "data-grid.client/message"
                              :event (apply str (repeat 100000 "["))}
                             {:type :x :terminal true}
                             nil]]
              (browser/send! browser message))
            (Thread/sleep 200)
            (is (= before (count @(:!payloads browser)))))
          (testing "and the program still runs"
            (browser/click! browser :all "data-grid__next-page")
            (is (browser/wait-for #(= (range 51 101) (browser/ids browser :all))))))))))
