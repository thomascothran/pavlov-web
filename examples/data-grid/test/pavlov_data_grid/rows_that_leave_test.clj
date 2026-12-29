(ns pavlov-data-grid.rows-that-leave-test
  "Selecting, copying and exporting, from what a browser sends to the text it gets, over
  real databases."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [next.jdbc :as jdbc]
            [pavlov-data-grid.browser :as browser]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.grid :as grid]
            [ring.core.protocols :as protocols]
            [tech.thomascothran.pavlov.bthread :as b])
  (:import (java.io ByteArrayOutputStream PipedInputStream PipedOutputStream)))

(def ^:private config
  {:label "All the things"
   :source {:table :things}
   :row-key [:id]
   :page-size 10
   :selection {:max 20}
   :export {:max-rows 100}
   :columns [{:id :id :label "ID" :sort? true :filter #{:=}}
             {:id :thing :column :thing_name :label "Name, or so"}]})

(defn- make-grid
  ([datasource changes] (make-grid datasource changes {}))
  ([datasource changes options]
   (grid/make-grid (merge config changes) (assoc options :datasource datasource))))

(defn- send! [browser event-type & {:as more}]
  (browser/send! browser (merge {:type (subs (str event-type) 1) :grid/id "all"} more)))

(defn- addresses [browser]
  (mapv (fn [[_ address]] (mapv parse-long (str/split address #"\.")))
        (re-seq #"data-row=\"([0-9.]+)\"" (browser/body browser :all))))

(defn- selected-text [browser]
  (browser/property browser :all "data-grid__selection-count" "textContent"))

(defn- toggle!
  "Click the checkbox of the row at a place on the page."
  [browser place & {:as more}]
  (send! browser :data-grid/row-toggled (merge {:row (nth (addresses browser) place)} more)))

(defn- shows? [browser ids]
  (browser/wait-for #(= ids (browser/ids browser :all))))

(defn- copied!
  "Ask for the selected rows. Return what comes."
  [browser]
  (let [before (count (browser/answers browser))]
    (send! browser :data-grid/copy-requested)
    (browser/wait-for #(get (browser/answers browser) before))))

(defn- url! [browser & {:as more}]
  (let [before (browser/property browser :all "data-grid__download" "href")]
    (send! browser :data-grid/export-clicked more)
    (browser/wait-for #(let [url (browser/property browser :all "data-grid__download" "href")]
                         (when (not= before url) url)))))

(defn- get-url [{:keys [page]} url]
  ((grid/export-handler page) {:request-method :get :uri url}))

(defn- body-text [response]
  (let [out (ByteArrayOutputStream.)]
    (protocols/write-body-to-stream (:body response) response out)
    (.toString out "UTF-8")))

(defn- exported!
  "The lines of the file."
  [browser & {:as more}]
  (str/split-lines (body-text (get-url browser (url! browser more)))))

(deftest rows-from-several-pages-are-copied-in-the-order-of-the-grid
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {})}
        (fn [browser]
          (is (shows? browser (range 1 11)))
          (testing "without a selection there is nothing to copy"
            (is (= [0 ""] (copied! browser))))
          (toggle! browser 3)
          (browser/click! browser :all "data-grid__next-page")
          (is (shows? browser (range 11 21)))
          (toggle! browser 1)
          (toggle! browser 0)
          (is (browser/wait-for #(= "3 selected" (selected-text browser))))
          (is (= [3 "4\tthing 4\r\n11\tthing 11\r\n12\tthing 12\r\n"] (copied! browser)))
          (testing "as it is now"
            (send! browser :data-grid/sort-clicked :column "id")
            (send! browser :data-grid/sort-clicked :column "id")
            (send! browser :data-grid/column-moved :column "id")
            (is (shows? browser (range 120 110 -1)))
            (is (= [3 "thing 12\t12\r\nthing 11\t11\r\nthing 4\t4\r\n"] (copied! browser)))
            (send! browser :data-grid/column-hidden :column "id")
            (is (= "thing 12\r\nthing 11\r\nthing 4\r\n" (second (copied! browser)))))
          (testing "also if a filter leaves them out"
            (send! browser :data-grid/filter-changed :column "id" :op "=" :value "7")
            (is (= [3 "thing 12\r\nthing 11\r\nthing 4\r\n"] (copied! browser)))
            (is (= ["\uFEFF\"Name, or so\"" "thing 12" "thing 11" "thing 4"]
                   (exported! browser :selected? true)))))))))

(deftest every-row-that-matches-is-exported
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {})}
        {:views {:all [["filter.id.eq" "7"]]}}
        (fn [browser]
          (is (shows? browser [7]))
          (is (= ["\uFEFFID,\"Name, or so\"" "7,thing 7"] (exported! browser)))))
      (browser/with-page {:all (make-grid datasource {})}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (browser/click! browser :all "data-grid__next-page")
          (let [url (url! browser)
                {:keys [status headers] :as response} (get-url browser url)]
            (is (= [200 "attachment; filename=\"all-the-things.csv\""]
                   [status (get headers "content-disposition")]))
            (testing "from the first page on, up to the limit"
              (is (= (cons "\uFEFFID,\"Name, or so\"" (map #(str % ",thing " %) (range 1 101)))
                     (str/split-lines (body-text response))))
              (is (= "The file has the first 100 of 120 rows"
                     (browser/property browser :all "data-grid__export-status"
                                       "textContent"))))
            (testing "but only once"
              (is (= 404 (:status (get-url browser url))))
              (is (= 404 (:status (get-url browser "/export/")))))
            (testing "and another click takes the place of the last"
              (let [old (url! browser)
                    new (url! browser)]
                (is (= 404 (:status (get-url browser old))))
                (is (str/includes? (body-text (get-url browser new)) "thing 100"))))))))))

(deftest a-scope-limits-what-leaves
  (databases/with-each
    (fn [datasource]
      (let [grids {:all (make-grid datasource {:export {}}
                                   {:scope (fn [{:keys [last-id]}] [:<= :id last-id])})}]
        (browser/with-page grids {:request {:last-id 3}}
          (fn [browser]
            (is (shows? browser [1 2 3]))
            (toggle! browser 2)
            (is (= ["3,thing 3"] (rest (exported! browser :selected? true))))
            (is (= 3 (count (rest (exported! browser)))))))))))

(deftest groups-export-the-rows-in-them
  (databases/with-each
    (fn [datasource]
      (let [readings {:source {:table :readings}
                      :export {}
                      :columns [{:id :id :label "ID" :sort? true}
                                {:id :region :label "Region" :group? true}
                                {:id :mood :label "Mood" :group? true}]}]
        (testing "only those of the group in focus"
          (browser/with-page {:all (make-grid datasource readings)}
            {:views {:all [["group" "region"] ["group" "mood"] ["focus.region" "east"]]}}
            (fn [browser]
              (is (browser/wait-for #(= "1 group" (browser/total browser :all))))
              (is (= (map str (range 1 61 4))
                     (map #(first (str/split % #",")) (rest (exported! browser))))))))
        (browser/with-page {:all (make-grid datasource readings)}
          {:views {:all [["group" "region"] ["group" "mood"]]}}
          (fn [browser]
            (is (browser/wait-for #(= "4 groups" (browser/total browser :all))))
            (is (= (map str (range 1 61))
                   (map #(first (str/split % #",")) (rest (exported! browser)))))
            (testing "and those of a group can be selected"
              (let [page (parse-long (second (re-find #"data-group=\"(\d+)\."
                                                      (browser/body browser :all))))]
                (doseq [address [[page 0] [page 0 0]]
                        :let [class (str "data-grid__group-rows[data-group=\""
                                         (str/join "." address) "\"]")]]
                  (send! browser :data-grid/group-opened :group address)
                  (is (browser/wait-for
                       #(= "shown" (browser/property browser :all class "data-state"))))))
              (send! browser :data-grid/page-selection-toggled)
              (is (browser/wait-for #(= "15 selected" (selected-text browser))))
              (let [[row-count text] (copied! browser)
                    group-of #(rest (str/split % #"\t"))]
                (is (= 15 row-count))
                (is (= 1 (count (set (map group-of (str/split-lines text))))))))))))))

(deftest a-key-can-be-of-any-type
  (databases/with-each
    (fn [datasource]
      (jdbc/execute! datasource
                     ["create table visits (visit uuid, seen_at timestamp, note varchar)"])
      (jdbc/execute! datasource
                     ["insert into visits values
                       ('11111111-1111-1111-1111-111111111111', '2026-01-01 10:00', 'first'),
                       ('11111111-1111-1111-1111-111111111111', '2026-01-02 10:00', 'second'),
                       ('22222222-2222-2222-2222-222222222222', null, 'third'),
                       ('33333333-3333-3333-3333-333333333333', null, 'fourth')"])
      (doseq [[row-key expected] {[:visit :seen_at] ["second" "third"]
                                  [:note] ["second" "third"]
                                  ;; Empty in two rows, which are then one.
                                  [:seen_at] ["fourth" "second" "third"]
                                  [:visit] ["first" "second" "third"]}]
        (testing row-key
          (browser/with-page
            {:all (make-grid datasource {:source {:table :visits}
                                         :row-key row-key
                                         :sort [[:note :asc]]
                                         :columns [{:id :note :label "Note" :sort? true}]})}
            (fn [browser]
              (browser/wait-until-loaded browser :all)
              ;; In the order of the note: first, fourth, second, third.
              (toggle! browser 2)
              (toggle! browser 3)
              (is (= expected (str/split-lines (second (copied! browser))))))))))))

(defn- show-selected
  "The link of PLAN.md: a grid shows only what is selected in another."
  []
  (b/step
   (fn [_state {:keys [type row-keys]}]
     [nil (cond-> {:wait-where {:data-grid/selection-changed {:grid/id :all}}}
            (not= :data-grid/condition-set type)
            (assoc :request
                   #{{:type :data-grid/condition-set
                      :grid/id :detail
                      :id :selected
                      :value (if (seq row-keys)
                               [:in :id (mapv :id row-keys)]
                               :none)}}))])))

(defn- say-what-to-do []
  (b/scenario
   [{:request #{{:type :data-grid/empty-text-set :grid/id :detail :text "Select a row"}}}
    {:wait-where {:data-grid/selection-changed {:grid/id :all}}}
    {:request #{{:type :data-grid/empty-text-set :grid/id :detail :text nil}}}]))

(deftest a-grid-can-follow-the-selection-of-another
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {}) :detail (make-grid datasource {})}
        {:bthreads (fn [_request] {:show-selected (show-selected)
                                   :say-what-to-do (say-what-to-do)})}
        (fn [browser]
          (browser/wait-until-loaded browser :all :detail)
          (is (= [] (browser/ids browser :detail)))
          (is (= "Select a row" (browser/status browser :detail)))
          (toggle! browser 6)
          (is (browser/wait-for #(= [7] (browser/ids browser :detail))))
          (toggle! browser 2)
          (is (browser/wait-for #(= [3 7] (sort (browser/ids browser :detail)))))
          (send! browser :data-grid/selection-cleared)
          (is (browser/wait-for #(= "No rows" (browser/status browser :detail)))))))))

(deftest a-query-that-fails-is-an-answer
  (databases/with-each
    (fn [datasource]
      (jdbc/execute! datasource ["create table gone as select 1 as id, 'x' as thing_name"])
      (browser/with-page {:all (make-grid datasource {:source {:table :gone}})}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (toggle! browser 0)
          (jdbc/execute! datasource ["drop table gone"])
          (with-redefs [*err* (java.io.StringWriter.)]
            (is (= [0 nil] (copied! browser)))
            (is (= 500 (:status (get-url browser (url! browser)))))))))))

(deftest a-file-arrives-as-the-rows-are-read
  ;; Each row takes a while, so all of them take far longer than the first few. DuckDB works
  ;; out the whole result first, and has no function that waits.
  (when-let [url (System/getenv "PG_TEST_URL")]
    (let [slow {:source {:sql ["select i as id, 'x' || pg_sleep(0.002) as thing_name
                                from generate_series(1, 20000) as t(i)"]}
                :count :none :page-size 1 :row-key [:id] :export {:max-rows 20000}}
          ;; Without an order, because sorting needs all rows first.
          grid (update-in (make-grid (jdbc/get-datasource {:jdbcUrl url}) slow)
                          [:config] dissoc :row-key)]
      (browser/with-page {:all grid}
        (fn [browser]
          (let [started-at (System/nanoTime)
                {:keys [body] :as response} (get-url browser (url! browser))
                in (PipedInputStream. 1000000)
                out (PipedOutputStream. in)
                writing (with-redefs [*err* (java.io.StringWriter.)]
                          (future (try (protocols/write-body-to-stream body response out)
                                       (catch Throwable _ :stopped))))]
            (is (pos? (.read in)))
            (is (> 15 (/ (- (System/nanoTime) started-at) 1e9)))
            ;; The user cancels.
            (.close in)
            (is (= :stopped (deref writing 10000 :still-writing)))))))))

(deftest a-file-that-is-cut-short-does-not-look-whole
  ;; DuckDB fails before the first row, which gives an error page.
  (when-let [url (System/getenv "PG_TEST_URL")]
    (let [breaks {:source {:sql ["select i as id, 1 / (5000 - i) as thing_name
                                  from generate_series(1, 6000) as t(i)"]}
                  :columns [{:id :id :label "ID"} {:id :thing_name :label "Name"}]
                  :count :none :row-key [:id] :export {:max-rows 6000}}
          grid (update-in (make-grid (jdbc/get-datasource {:jdbcUrl url}) breaks)
                          [:config] dissoc :row-key)
          !closed? (atom false)
          out (proxy [ByteArrayOutputStream] [] (close [] (reset! !closed? true)))]
      (browser/with-page {:all grid}
        (fn [browser]
          (let [{:keys [body] :as response} (get-url browser (url! browser))]
            (with-redefs [*err* (java.io.StringWriter.)]
              (is (thrown? Exception (protocols/write-body-to-stream body response out))))
            (is (pos? (.size ^ByteArrayOutputStream out)))
            ;; Closing it would tell the browser that this was all.
            (is (false? @!closed?))))))))

(deftest selecting-needs-a-key
  (databases/with-each
    (fn [datasource]
      (is (thrown-with-msg? Exception #":selection needs a :row-key"
                            (grid/make-grid (dissoc config :row-key)
                                            {:datasource datasource}))))))
