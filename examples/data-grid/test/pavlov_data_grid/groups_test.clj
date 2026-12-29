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
                       (re-seq #"class=\"data-grid__aggregate\">(.*?</span>[^<]*)</span>"
                               others))}))

(defn- group-property [browser address class member]
  (browser/property browser :all
                    (str class "[data-group=\"" (str/join "." address) "\"]") member))

(defn- open! [browser address]
  (browser/send! browser {:type "data-grid.client/message"
                          :event (pr-str {:type :data-grid/group-opened
                                          :grid/id :all :group address})}))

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
        (re-seq #"role=\"row\"><div[^>]*>(\d+)<" html)))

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
                          (groups (browser/body browser :all))))))))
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
                (is (= (if (< 4 row-count) (str "The first 4 of " row-count " rows") "")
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
