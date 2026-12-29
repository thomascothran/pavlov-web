(ns pavlov-data-grid.groups-test
  "Groups, from what a browser sends to what it shows, over real databases. What they
  should be is worked out here from the rows."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dev.onionpancakes.chassis.core :as chassis]
            [next.jdbc :as jdbc]
            [pavlov-data-grid.browser :as browser]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.grid :as grid])
  (:import (java.time LocalDateTime)))

(def ^:private config
  {:label "Readings"
   :source {:table :readings}
   :row-key [:id]
   :page-size 7
   :max-group-depth 3
   :columns [{:id :id :label "ID" :sort? true}
             {:id :name :label "Name" :group? true}
             {:id :region :label "Region" :sort? true :group? true
              :filter #{:in} :options ["east" "west" "north"]}
             {:id :amount :label "Amount" :sort? true :group? true
              :filter #{:>=} :aggregates [:max :min :sum]}
             {:id :price :label "Price" :group? true :format "0.00" :aggregates [:avg]}
             {:id :day :label "Day" :group? true}
             {:id :at :column :taken_at :label "At" :group? true :aggregates [:max]}
             {:id :ok :label "OK" :sort? true :group? true}
             {:id :mood :label "Mood" :group? true :sort? true}]})

(defn- make-grid
  ([datasource] (make-grid datasource {} {}))
  ([datasource changes options]
   (grid/make-grid (merge config changes) (assoc options :datasource datasource))))

;; What a browser shows

(defn- text [html]
  (-> html
      (str/replace #"<[^>]*>" "")
      (str/replace "&#39;" "'")
      (str/replace #"\s+" " ")
      str/trim))

(defn- groups
  "The groups in HTML, as `[address label count cells]`."
  [html]
  (for [[_ address toggle others]
        (re-seq #"(?s)<button class=\"data-grid__group-toggle\"[^>]*data-group=\"([0-9.]+)\"[^>]*>(.*?)</button>(.*?)<div class=\"data-grid__group-rows\""
                (or html ""))
        :let [part #(some-> (re-find (re-pattern (str "group-" % "[^>]*>(.*?)</span>")) toggle)
                            second text)]]
    {:address (mapv parse-long (str/split address #"\."))
     :label (part "value")
     :count (parse-long (re-find #"^[0-9]+" (part "count")))
     :aggregates (into []
                       (map (fn [[_ aggregate]] (text aggregate)))
                       ;; They are beside the label too, for when their column is first.
                       (re-seq #"class=\"data-grid__aggregate\">(.*?</span>[^<]*)</span>"
                               (str/replace others #"(?s)^.*?(?=<div class=\"data-grid__cell|$)"
                                            "")))}))

(defn- group-property [browser address class member]
  (browser/property browser :all
                    (str class "[data-group=\"" (str/join "." address) "\"]") member))

(defn- open! [browser address]
  (browser/send! browser {:type "data-grid.client/message"
                          :event (pr-str {:type :data-grid/group-opened
                                          :grid/id :all :group address})}))

(defn- focus! [browser address]
  (browser/send! browser {:type "data-grid.client/message"
                          :event (pr-str {:type :data-grid/group-focused
                                          :grid/id :all :group address})}))

(defn- press!
  "Press a button of a group."
  [browser address class]
  (browser/click! browser :all (str class "[data-group=\"" (str/join "." address) "\"]")))

(defn- close! [browser address]
  (browser/send! browser {:type "data-grid.client/message"
                          :event (pr-str {:type :data-grid/group-closed
                                          :grid/id :all :group address})}))

(defn- body-of [browser address]
  (group-property browser address "data-grid__group-body" "innerHTML"))

(defn- state-of [browser address]
  (group-property browser address "data-grid__group-rows" "data-state"))

(defn- opened
  "Open a group, and return the HTML of what is in it."
  [browser address]
  (open! browser address)
  (is (browser/wait-for #(= "shown" (state-of browser address))) (pr-str address))
  (body-of browser address))

(defn- ids [html]
  (mapv (comp parse-long second)
        (re-seq #"role=\"row\"><div[^>]*>(\d+)<" (or html ""))))

(defn- shown-groups
  "The groups of the page, once it has some that are not of the page `before`."
  ([browser] (shown-groups browser nil))
  ([browser before]
   (browser/wait-for #(let [now (seq (groups (browser/body browser :all)))]
                        (when (and now (not= (ffirst (map :address before))
                                             (ffirst (map :address now))))
                          now)))))

;; What it should show

(defn- label [value]
  (cond
    (nil? value) "No value"
    (boolean? value) (if value "Yes" "No")
    (instance? LocalDateTime value) (str (str/replace (str value) "T" " ") ":00")
    :else (str value)))

(defn- expected-groups [column rows]
  (set (for [[value rows] (group-by column rows)]
         [(if (= :price column)
            (if value (format "%.2f" value) "No value")
            (label value))
          (count rows)])))

(defn- having [column label-text rows]
  (filter #(= label-text (if (and (= :price column) (:price %))
                           (format "%.2f" (:price %))
                           (label (column %))))
          rows))

(deftest every-row-is-in-its-group
  (databases/with-each
    (fn [datasource]
      ;; All on one page, whatever the column.
      (let [grid (make-grid datasource {:page-size 70 :group-page-size 70} {})]
        (doseq [columns [[:region] [:name] [:amount] [:price] [:day] [:at] [:ok] [:mood]
                         [:region :mood] [:ok :name] [:day :region :ok]]]
          (testing (pr-str columns)
            (browser/with-page {:all grid}
              {:views {:all (mapv #(vector "group" (name %)) columns)}}
              (fn [browser]
                (browser/wait-until-loaded browser :all)
                (is (= (let [n (count (group-by (first columns) databases/readings))]
                         (str n " groups"))
                       (browser/total browser :all)))
                (letfn [(check [html [column & inner] rows]
                          (let [groups (groups html)]
                            (is (= (expected-groups column rows)
                                   (set (map (juxt :label :count) groups))))
                            ;; Every group of the first level, and the first in each.
                            (doseq [{:keys [address label]} (if (= 2 (count (:address (first groups))))
                                                              groups
                                                              (take 1 groups))
                                    :let [html (opened browser address)
                                          rows (having column label rows)]]
                              (if inner
                                (check html inner rows)
                                (is (= (map :id rows) (ids html)))))))]
                  (check (browser/body browser :all) columns databases/readings))))))))))

(deftest a-group-has-its-aggregates
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource)} {:views {:all [["group" "region"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [east (first (filter #(= "east" (:label %)) (groups (browser/body browser :all))))
                rows (having :region "east" databases/readings)
                amounts (keep :amount rows)
                prices (keep :price rows)]
            (is (= [(str "max " (apply max amounts))
                    (str "min " (apply min amounts))
                    (str "sum " (apply + amounts))
                    (str "avg " (.toPlainString
                                 (.setScale (with-precision 20
                                              (/ (apply + prices) (bigdec (count prices))))
                                            2 java.math.RoundingMode/HALF_UP)))
                    (str "max " (label (last (sort (map :at rows)))))]
                   (:aggregates east)))))))))

(deftest groups-have-an-order
  (databases/with-each
    (fn [datasource]
      (let [labels (fn [& params]
                     (browser/with-page {:all (make-grid datasource)} {:views {:all (vec params)}}
                       (fn [browser]
                         (browser/wait-until-loaded browser :all)
                         (map :label (groups (browser/body browser :all))))))
            largest-first (->> databases/readings
                               (group-by :region)
                               (sort-by (fn [[region rows]]
                                          [(- (apply max (keep :amount rows)))
                                           (nil? region) region]))
                               (map (comp label key)))]
        (testing "by value, with no value last"
          (is (= ["east" "north" "west" "No value"] (labels ["group" "region"])))
          (is (= ["west" "north" "east" "No value"]
                 (labels ["group" "region"] ["sort" "region.desc"]))))
        (testing "by the first aggregate of a column"
          (is (= largest-first (labels ["group" "region"] ["sort" "amount.desc"]))))
        (testing "and not by a column that says nothing about them"
          (is (= ["east" "north" "west" "No value"]
                 (labels ["group" "region"] ["sort" "ok.desc"] ["sort" "id.desc"]))))
        (testing "nor by the row key, which only the rows need"
          (browser/with-page
            {:all (make-grid datasource
                             {:columns [{:id :id :label "ID" :aggregates [:max]}
                                        {:id :region :label "Region" :group? true}]}
                             {})}
            {:views {:all [["group" "region"]]}}
            (fn [browser]
              (browser/wait-until-loaded browser :all)
              (is (= [["east" ["max 57"]] ["north" ["max 59"]] ["west" ["max 58"]]
                      ["No value" ["max 60"]]]
                     (map (juxt :label :aggregates)
                          (groups (browser/body browser :all)))))
              (testing "which are beside the label too, for when that column is first"
                (is (= "max 57"
                       (text (second (re-find #"first-aggregates\" data-column=\"id\">(.*?</span>[^<]*)</span>"
                                              (browser/body browser :all))))))))))
        (testing "a type of the database's own goes by its text"
          (is (= ["tense" "calm"] (labels ["group" "mood"] ["sort" "mood.desc"]))))))))

(deftest a-group-has-the-filters-scope-and-order-of-the-grid
  (databases/with-each
    (fn [datasource]
      (browser/with-page
        {:all (make-grid datasource {:group-page-size 4}
                         {:scope (constantly [:= :ok true])})}
        {:views {:all [["group" "region"] ["filter.amount.gte" "0"] ["sort" "id.desc"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [rows (filter #(and (:ok %) (:amount %) (<= 0 (:amount %))) databases/readings)
                page (groups (browser/body browser :all))]
            (is (= (expected-groups :region rows) (set (map (juxt :label :count) page))))
            (doseq [{:keys [address label] row-count :count} page
                    :let [expected (reverse (map :id (having :region label rows)))
                          shown (ids (opened browser address))]]
              (is (= (take 4 expected) shown))
              (testing "it says how many it leaves out"
                (is (= (if (< 4 row-count) (str "1–4 of " row-count " rows") "")
                       (group-property browser address "data-grid__group-status"
                                       "textContent")))))))))))

(deftest grouping-by-hand
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource)}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (browser/click! browser :all "data-grid__next-page")
          (is (browser/wait-for #(= "2" (browser/page-number browser :all))))
          (let [add! #(browser/send! browser {:type "data-grid.client/message"
                                              :event (pr-str {:type :data-grid/grouping-added
                                                              :grid/id :all :column %})})
                _ (add! :region)
                page (shown-groups browser)
                region (:address (first page))]
            (is (= 4 (count page)))
            (is (= "1" (browser/page-number browser :all)))
            (is (browser/wait-for #(= "4 groups" (browser/total browser :all))))
            (is (= [["group" "region"]] (browser/view browser :all)))
            (testing "the button of an open group closes it"
              (opened browser region)
              (is (= [true "{:type :data-grid/group-closed"]
                     (let [property #(group-property browser region
                                                     "data-grid__group-toggle" %)]
                       [(parse-boolean (str (property "aria-expanded")))
                        (first (str/split (property "pavlov-send") #","))])))
              (close! browser region)
              (is (browser/wait-for #(= ["closed" "" true]
                                        [(state-of browser region)
                                         (body-of browser region)
                                         (group-property browser region
                                                         "data-grid__group-rows"
                                                         "hidden")]))))
            (testing "a new grouping has new groups, and a click on an old one does nothing"
              (add! :ok)
              (let [page (shown-groups browser page)
                    _ (browser/wait-until-loaded browser :all)
                    before (count @(:!payloads browser))]
                (is (not= region (:address (first page))))
                (open! browser region)
                (open! browser (conj (:address (first page)) 0))
                (open! browser [(ffirst (map :address page)) 99])
                (Thread/sleep 150)
                (is (= before (count @(:!payloads browser))))
                (testing "what is in a closed group cannot be opened"
                  (let [outer (:address (first page))
                        inner (:address (first (groups (opened browser outer))))]
                    (is (= "shown" (do (opened browser inner) (state-of browser inner))))
                    (close! browser outer)
                    (is (browser/wait-for #(= "closed" (state-of browser outer))))
                    (let [before (count @(:!payloads browser))]
                      (open! browser inner)
                      (Thread/sleep 150)
                      (is (= before (count @(:!payloads browser)))))))))))))))

(deftest a-column-dropped-on-the-bar
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource)}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [drop! (fn [column before]
                        ;; Strings, because the browser has no keywords.
                        (browser/send! browser
                                       {:type "data-grid.client/message"
                                        :event (pr-str {:type :data-grid/grouping-placed
                                                         :grid/id :all})
                                        :dropped {:column column :before before :type "x"}}))
                view-after (fn [expected]
                             (is (browser/wait-for #(= expected (browser/view browser :all)))))]
            (drop! "region" nil)
            (view-after [["group" "region"]])
            (drop! "nonsense" nil)
            (drop! "mood" "nonsense")
            (drop! "mood" "region")
            (view-after [["group" "mood"] ["group" "region"]])))))))

(deftest groups-have-pages
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {:page-size 4} {})}
        {:views {:all [["group" "amount"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (is (= (expected-groups :amount databases/readings)
                 (loop [seen [] page (groups (browser/body browser :all))]
                   (let [seen (into seen (map (juxt :label :count)) page)]
                     (if (browser/click! browser :all "data-grid__next-page")
                       (recur seen (shown-groups browser page))
                       (do (is (apply distinct? seen))
                           (set seen))))))))))))

(deftest a-group-that-fails-leaves-the-rest-alone
  (databases/with-each
    (fn [datasource]
      ;; Its rows fail only when something reads `shown`, which groups do not.
      (jdbc/execute! datasource ["create table texts as select 'a' as kind, 'x' as shown
                                  union all select 'b', '1'"])
      (let [log (java.io.StringWriter.)]
        (with-redefs [*err* log]
          (browser/with-page
            {:all (grid/make-grid
                   {:label "Texts"
                    :source {:sql ["select kind, cast(shown as integer) as shown from texts"]}
                    :columns [{:id :kind :label "Kind" :group? true}
                              {:id :shown :label "Shown"}]}
                   {:datasource datasource})}
            {:views {:all [["group" "kind"]]}}
            (fn [browser]
              (browser/wait-until-loaded browser :all)
              (let [[bad good] (map :address (groups (browser/body browser :all)))
                    says #(group-property browser bad "data-grid__group-status" "textContent")]
                (open! browser bad)
                (is (browser/wait-for #(= "Could not load this group" (says))))
                (is (false? (group-property browser bad "data-grid__group-retry" "hidden")))
                (is (str/includes? (opened browser good) ">1<"))
                (is (= "shown" (browser/state browser :all)))
                (testing "and can be tried again"
                  (jdbc/execute! datasource ["update texts set shown = '7' where kind = 'a'"])
                  (is (str/includes? (opened browser bad) ">7<"))
                  (is (true? (group-property browser bad "data-grid__group-retry"
                                             "hidden"))))))))
        (is (str/includes? (str log) "query failed grid=:all"))))))

(deftest only-a-grid-with-groups-has-the-bar
  (databases/with-each
    (fn [datasource]
      (let [html (fn [changes]
                   (let [grid (make-grid datasource changes {})]
                     (chassis/html (grid/shell (grid/make-page {:grids {:all grid}}) :all))))]
        (is (str/includes? (html {}) "data-grid__group-bar"))
        (is (str/includes? (html {}) "role=\"treegrid\""))
        (let [plain (html {:columns [{:id :id :label "ID"}]})]
          (is (not (str/includes? plain "data-grid__toolbar")))
          (is (str/includes? plain "role=\"grid\"")))))))

(deftest a-group-in-focus-is-the-whole-grid
  (databases/with-each
    (fn [datasource]
      (let [grid (make-grid datasource {:page-size 70} {})]
        (doseq [column [:region :name :amount :price :day :at :ok :mood]
                :let [view [["group" (name column)]]
                      page (browser/with-page {:all grid} {:views {:all view}}
                             (fn [browser]
                               (browser/wait-until-loaded browser :all)
                               (groups (browser/body browser :all))))]
                {:keys [address label] row-count :count} page
                :let [expected (map :id (having column label databases/readings))]]
          (testing (pr-str column label)
            (let [shown? (fn [browser]
                           (browser/wait-for
                            #(and (= expected (browser/ids browser :all))
                                  (= (str row-count (if (= 1 row-count) " row" " rows"))
                                     (browser/total browser :all)))))
                  link (browser/with-page {:all grid} {:views {:all view}}
                         (fn [browser]
                           (browser/wait-until-loaded browser :all)
                           (focus! browser address)
                           (is (shown? browser))
                           (is (= label
                                  (browser/property
                                   browser :all
                                   "data-grid__crumb[data-place=\"1\"] .data-grid__group-value"
                                   "textContent")))
                           (browser/view browser :all)))]
              (testing "and a link leads there"
                (browser/with-page {:all grid} {:views {:all link}}
                  (fn [browser] (is (shown? browser))))))))))))

(deftest a-focus-on-numbers-and-times-of-every-kind
  (databases/with-each
    (fn [datasource]
      (jdbc/execute! datasource
                     ["create table kinds as
                       select i as id, cast(i / 10.0 as real) as r,
                              cast(i / 10.0 as double precision) as d,
                              cast(1e200 * i as double precision) as big,
                              cast(i as bigint) * 1000000000000 as b,
                              cast(i / 8.0 as numeric(30, 10)) as n,
                              sum(i) over (order by i) as s,
                              timestamp '2026-01-02 03:04:05.678' + i * interval '1 minute' as t,
                              timestamptz '2026-01-02 03:04:05.678+02' + i * interval '1 minute' as tz
                       from generate_series(1, 5) as t(i)"])
      (doseq [column [:r :d :big :b :n :s :t :tz]]
        (testing column
          (let [grid (grid/make-grid {:label "Kinds" :source {:table :kinds} :row-key [:id]
                                      :columns [{:id :id :label "ID"}
                                                {:id column :label "Value" :group? true}]}
                                     {:datasource datasource})
                shown? (fn [browser] (browser/wait-for #(= [3] (browser/ids browser :all))))
                link (browser/with-page {:all grid} {:views {:all [["group" (name column)]]}}
                       (fn [browser]
                         (browser/wait-until-loaded browser :all)
                         (is (= [3] (ids (opened browser [1 2]))))
                         (focus! browser [1 2])
                         (is (shown? browser))
                         (browser/view browser :all)))]
            (browser/with-page {:all grid} {:views {:all link}}
              (fn [browser] (is (shown? browser) (pr-str link))))))))))

(deftest a-focus-within-groups-and-the-way-back
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {:page-size 70} {})}
        {:views {:all [["group" "region"] ["group" "ok"] ["group" "mood"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [page (groups (browser/body browser :all))
                east (first page)
                yes (first (filter #(= "Yes" (:label %))
                                   (groups (opened browser (:address east)))))
                rows (having :ok "Yes" (having :region "east" databases/readings))]
            (focus! browser (:address yes))
            (let [inside (shown-groups browser page)]
              (is (= (expected-groups :mood rows) (set (map (juxt :label :count) inside))))
              (is (= [["focus.ok" "true"] ["focus.region" "east"]
                      ["group" "region"] ["group" "ok"] ["group" "mood"]]
                     (browser/view browser :all)))
              (testing "its groups open as others do"
                (is (= (map :id (having :mood (:label (first inside)) rows))
                       (ids (opened browser (:address (first inside)))))))
              (browser/send! browser {:type "data-grid.client/message"
                                      :event (pr-str {:type :data-grid/focus-left
                                                      :grid/id :all :depth 1})})
              (let [outside (shown-groups browser inside)]
                (is (= (expected-groups :ok (having :region "east" databases/readings))
                       (set (map (juxt :label :count) outside))))))))))))

(deftest a-group-has-pages
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource {:group-page-size 4} {})}
        {:views {:all [["group" "region"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [{:keys [address label]} (first (groups (browser/body browser :all)))
                pages (partition-all 4 (map :id (having :region label databases/readings)))
                shows? (fn [page range]
                         (browser/wait-for
                          #(= [page (str range " of 15 rows") "shown" false]
                              [(ids (body-of browser address))
                               (group-property browser address "data-grid__group-status"
                                               "textContent")
                               (state-of browser address)
                               (group-property browser address "data-grid__group-pager"
                                               "hidden")])))]
            (open! browser address)
            (is (shows? (first pages) "1–4"))
            (is (not (press! browser address "data-grid__group-previous")))
            (doseq [[class page range] [["next" (second pages) "5–8"]
                                        ["last" (last pages) "13–15"]
                                        ["previous" (nth pages 2) "9–12"]
                                        ["first" (first pages) "1–4"]]]
              (is (press! browser address (str "data-grid__group-" class)))
              (is (shows? page range))))))
      (testing "of groups too, whose number is unknown"
        (browser/with-page {:all (make-grid datasource {:group-page-size 4} {})}
          {:views {:all [["group" "region"] ["group" "amount"]]}}
          (fn [browser]
            (browser/wait-until-loaded browser :all)
            (let [{:keys [address label]} (first (groups (browser/body browser :all)))
                  rows (having :region label databases/readings)
                  status #(group-property browser address "data-grid__group-status"
                                          "textContent")]
              (is (= (expected-groups :amount rows)
                     (loop [seen [] page (groups (opened browser address))]
                       (let [seen (into seen (map (juxt :label :count)) page)
                             before (:address (first page))]
                         ;; The rows of one that is not on the first page.
                         (when (< 4 (count seen))
                           (is (= (map :id (having :amount (:label (first page)) rows))
                                  (ids (opened browser before)))))
                         (if (press! browser address "data-grid__group-next")
                           (recur seen
                                  (browser/wait-for
                                   #(let [page (groups (body-of browser address))]
                                      (when (and (not= before (:address (first page)))
                                                 (= "shown" (state-of browser address)))
                                        page))))
                           (do (is (re-matches #"Groups [0-9]+–[0-9]+" (status)))
                               (is (apply distinct? seen))
                               (set seen))))))))))))))

(deftest groups-stay-open-in-another-order
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource)}
        {:views {:all [["group" "region"] ["group" "ok"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [page (groups (browser/body browser :all))
                labelled (fn [label groups] (first (filter #(= label (:label %)) groups)))
                yes (labelled "Yes" (groups (opened browser (:address (labelled "west" page)))))
                rows (map :id (having :ok "Yes" (having :region "west" databases/readings)))]
            (is (= rows (ids (opened browser (:address yes)))))
            (browser/send! browser {:type "data-grid.client/message"
                                    :event (pr-str {:type :data-grid/sort-clicked
                                                    :grid/id :all :column :id})})
            (browser/send! browser {:type "data-grid.client/message"
                                    :event (pr-str {:type :data-grid/sort-clicked
                                                    :grid/id :all :column :id})})
            (is (= (reverse rows)
                   (browser/wait-for
                    #(let [west (labelled "west" (groups (browser/body browser :all)))
                           yes (labelled "Yes" (groups (body-of browser (:address west))))
                           shown (ids (some->> yes :address (body-of browser)))]
                       (when (= (reverse rows) shown)
                         shown)))))
            (testing "and the others are closed"
              (is (= 2 (count (filter (fn [[_ properties]]
                                        (= "shown" (get properties "data-state")))
                                      (filter (fn [[selector _]]
                                                (str/includes? selector "group-rows[data-group=\"3"))
                                              (browser/dom browser)))))))))))))
