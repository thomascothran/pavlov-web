(ns pavlov-data-grid.views-test
  "Sorting, filtering and links, from what a browser sends to the rows that it
  gets, over real databases."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.browser :as browser]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.grid :as grid]
            [tech.thomascothran.pavlov.bthread :as b])
  (:import (java.time LocalDate LocalDateTime)
           (java.util Random)))

(def ^:private operators
  "The filters of each column. The name is the one in links."
  (update-vals
   {:name ["contains" "not-contains" "eq" "neq"]
    :region ["in" "not-in"]
    :amount ["eq" "neq" "gt" "gte" "lt" "lte" "between"]
    :price ["neq" "gt" "gte" "lt" "lte" "between"]
    :day ["eq" "neq" "gt" "gte" "lt" "lte" "between"]
    :at ["gt" "gte" "lt" "lte" "between"]
    :ok ["eq" "neq"]
    :mood ["contains" "not-contains" "eq" "neq"]}
   #(conj % "empty" "not-empty")))

(def ^:private config-operator
  {"contains" :contains "eq" := "gt" :> "gte" :>= "lt" :< "lte" :<=
   "between" :between "in" :in "not-contains" :not-contains "neq" :not= "not-in" :not-in
   "empty" :empty "not-empty" :not-empty})

(def ^:private config
  {:label "Readings"
   :source {:table :readings}
   :row-key [:id]
   :page-size 7
   :columns (into [{:id :id :label "ID"}]
                  (for [id [:name :region :amount :price :day :at :ok :mood]]
                    (cond-> {:id id
                             :label (name id)
                             :sort? true
                             :max-conditions 3
                             :filter (set (map config-operator (operators id)))}
                      (= :at id) (assoc :column :taken_at)
                      (= :region id) (assoc :options ["east" "west" "north"]))))})

(defn- make-grid
  ([datasource] (make-grid datasource {}))
  ([datasource changes]
   (grid/make-grid (merge config changes) {:datasource datasource})))

;; What the rows should be, worked out without a database

(def ^:private parse
  {:amount parse-long
   :price bigdec
   :day #(LocalDate/parse %)
   :at #(LocalDateTime/parse %)
   :ok parse-boolean})

(defn- meets?
  "True if a row meets one condition, `[operator & texts]`."
  [row column [operator & texts]]
  (let [value (column row)
        parse (parse column identity)
        compared (fn [text] (compare value (parse text)))]
    (if (nil? value)
      ;; What leaves out one value does not leave out a row without any.
      (contains? #{"empty" "not-contains" "neq" "not-in"} operator)
      (case operator
        "empty" false
        "not-empty" true
        "not-contains" (not (meets? row column (cons "contains" texts)))
        "neq" (not (meets? row column (cons "eq" texts)))
        "not-in" (not (meets? row column (cons "in" texts)))
        "contains" (str/includes? (str/lower-case value) (str/lower-case (first texts)))
        "eq" (zero? (compared (first texts)))
        "gt" (pos? (compared (first texts)))
        "gte" (not (neg? (compared (first texts))))
        "lt" (neg? (compared (first texts)))
        "lte" (not (pos? (compared (first texts))))
        "in" (contains? (set texts) value)
        "between" (let [[from to] texts]
                    (and (or (= "" from) (not (neg? (compared from))))
                         (or (= "" to) (not (pos? (compared to))))))))))

(defn- matches?
  "A filter is `[column & condition]`, or `[column :all & conditions]`, or the same
  with `:any`."
  [row [column match & conditions :as filter]]
  (case match
    :all (every? #(meets? row column %) conditions)
    :any (boolean (some #(meets? row column %) conditions))
    (meets? row column (rest filter))))

(defn- in-order
  "Compare two rows. Empty values come last in either direction."
  [order a b]
  (or (first (remove zero?
                     (for [[column direction] order
                           :let [x (column a)
                                 y (column b)]]
                       (cond
                         (and (nil? x) (nil? y)) 0
                         (nil? x) 1
                         (nil? y) -1
                         (= :asc direction) (compare x y)
                         :else (compare y x)))))
      (compare (:id a) (:id b))))

(defn- expected-ids
  [{:keys [filters order]}]
  (->> databases/readings
       (filter (fn [row] (every? #(matches? row %) filters)))
       (sort (partial in-order order))
       (mapv :id)))

;; Any view

(defn- choose [^Random random coll]
  (nth coll (.nextInt random (count coll))))

(defn- shuffle-with [^Random random coll]
  (let [items (java.util.ArrayList. ^java.util.Collection coll)]
    (java.util.Collections/shuffle items random)
    (vec items)))

(defn- random-text
  "A value from the rows, as a browser would send it."
  [random column]
  (if (= :name column)
    (choose random ["a" "BETA" "%" "_" "50!" "'" "alpha" "zz"])
    (str (choose random (keep column databases/readings)))))

(defn- random-condition
  [random column]
  (let [operator (choose random (operators column))
        [a b] (sort-by #((parse column identity) %)
                       (repeatedly 2 #(random-text random column)))]
    (into [operator]
          (case operator
            ("empty" "not-empty") []
            "between" (choose random [[a b] [a ""] ["" b]])
            ("in" "not-in") (distinct [a b])
            [a]))))

(defn- random-filter
  [random column]
  (let [conditions (repeatedly (choose random [1 1 2 3]) #(random-condition random column))]
    (if (next conditions)
      (into [column (choose random [:all :any])] conditions)
      (into [column] (first conditions)))))

(defn- random-view
  [random]
  (let [columns (shuffle-with random (keys operators))]
    {:filters (mapv #(random-filter random %) (take (choose random [0 1 1 2 3]) columns))
     ;; Not by text: databases differ in how they order letters.
     :order (mapv #(vector % (choose random [:asc :desc]))
                  (take (choose random [0 1 2 3])
                        (shuffle-with random [:region :amount :price :day :at :ok])))}))

(defn- filter->params
  [[column match & conditions :as filter]]
  (let [prefix (str "filter." (name column) ".")]
    (concat
     (for [[place [operator & texts]]
           (map vector [prefix (str prefix "2.") (str prefix "3.")]
                (if (keyword? match) conditions [(rest filter)]))
           text (or texts [""])]
       [(str place operator) text])
     (when (= :any match)
       [[(str prefix "match") "any"]]))))

(defn- view->params
  [{:keys [filters order]}]
  (concat
   (mapcat filter->params filters)
   (for [[column direction] order]
     ["sort" (str (name column) "." (name direction))])))

(defn- walk-pages
  "The IDs on all pages, from the first."
  [browser]
  (loop [ids (browser/ids browser :all)
         all ids]
    (if (browser/click! browser :all "data-grid__next-page")
      (let [next-ids (browser/wait-for
                      #(let [now (browser/ids browser :all)]
                         (when (not= ids now) now)))]
        (recur next-ids (into all next-ids)))
      all)))

(deftest every-matching-row-is-on-exactly-one-page
  (databases/with-each
    (fn [datasource]
      (let [grid (make-grid datasource)
            random (Random. 42)]
        (doseq [_ (range 150)
                :let [view (random-view random)
                      expected (expected-ids view)
                      params (sort-by first (view->params view))]]
          (testing (pr-str view)
            (browser/with-page {:all grid} {:views {:all (vec params)}}
              (fn [browser]
                (browser/wait-until-loaded browser :all)
                (is (= (str (count expected) (if (= 1 (count expected)) " row" " rows"))
                       (browser/total browser :all)))
                (is (= expected (walk-pages browser)))
                (is (= "" (str/replace (browser/status browser :all) "No rows" "")))))))))))

;; What a user does

(defn- shows
  "Wait until the grid shows the first page of a view."
  [browser view]
  (let [expected (take 7 (expected-ids view))]
    (is (browser/wait-for #(= expected (browser/ids browser :all)))
        (str "expected " (pr-str expected) " got " (pr-str (browser/ids browser :all))))))

(defn- click-heading! [browser column shift?]
  (browser/send! browser {:type "data-grid.client/message"
                          :event (pr-str {:type :data-grid/sort-clicked
                                          :grid/id :all
                                          :column column})
                          :shift? shift?}))

(defn- change! [browser column field value]
  (browser/send! browser {:type "data-grid.client/message"
                          :event (pr-str {:type :data-grid/filter-changed
                                          :grid/id :all
                                          :column column
                                          :field field})
                          :value value}))

(deftest sorting-and-filtering-by-hand
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource)}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (browser/click! browser :all "data-grid__next-page")
          (is (browser/wait-for #(= (range 8 15) (browser/ids browser :all))))
          (testing "a new order leads back to the first page"
            (click-heading! browser :amount false)
            (shows browser {:order [[:amount :asc]]})
            (is (= "1" (browser/page-number browser :all))))
          (click-heading! browser :region true)
          (click-heading! browser :region true)
          (shows browser {:order [[:amount :asc] [:region :desc]]})
          (is (= "60 rows" (browser/total browser :all)))
          (testing "and so does a filter, which also counts again"
            (browser/click! browser :all "data-grid__next-page")
            (is (browser/wait-for #(= "2" (browser/page-number browser :all))))
            (change! browser :name :from "50%")
            (shows browser {:order [[:amount :asc] [:region :desc]]
                            :filters [[:name "contains" "50%"]]})
            (is (= "1" (browser/page-number browser :all)))
            (is (browser/wait-for #(= "10 rows" (browser/total browser :all)))))
          (testing "a mistake asks for nothing"
            (let [rows-sent (fn [] (count (filter #(str/includes? % "innerHTML")
                                                  @(:!payloads browser))))
                  before (rows-sent)]
              (change! browser :amount :from "x")
              (is (browser/wait-for
                   #(= "Enter a whole number"
                       (browser/property
                        browser :all
                        (str "data-grid__filter[data-column=\"amount\"]"
                             " .data-grid__filter-condition[data-condition=\"1\"]"
                             " .data-grid__filter-error")
                        "textContent"))))
              (Thread/sleep 100)
              (is (= before (rows-sent)))))
          (testing "the browser has the view for its address"
            (is (= [["filter.name.contains" "50%"]
                    ["sort" "amount.asc"] ["sort" "region.desc"]]
                   (browser/view browser :all)))))))))

(deftest a-link-can-have-anything
  (databases/with-each
    (fn [datasource]
      (browser/with-page
        {:all (make-grid datasource {:sort [[:amount :desc]]})
         :other (make-grid datasource)}
        {:views {:all [["page" "2"]
                       ["sort" "id.asc"]
                       ["sort" "amount.asc; drop table readings"]
                       ["filter.name.eq" "x' or 1=1 --"]
                       ["filter.name.contains" "a"]
                       ["filter.id.eq" "1"]
                       ["filter.taken_at.gt" "2026-01-01T00:00"]
                       ["filter.price.gt" "0 or 1=1"]]
                 :other [["filter.name.eq" "x' or 1=1 --"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all :other)
          (testing "what is not allowed is left out, and the rest applies"
            (let [expected (expected-ids {:order [[:amount :desc]]
                                          :filters [[:name "contains" "a"]]})]
              (is (= (take 7 (drop 7 expected)) (browser/ids browser :all)))
              (is (= (str (count expected) " rows") (browser/total browser :all)))))
          (testing "and the browser hears of the view that is left"
            (is (= [["filter.name.contains" "a"] ["page" "2"]] (browser/view browser :all))))
          (testing "values are only values"
            (is (= "0 rows" (browser/total browser :other)))
            (is (nil? (browser/view browser :other)))))))))

(deftest a-restored-view-takes-one-query
  (databases/with-each
    (fn [datasource]
      (let [grid (make-grid datasource)
            view {:order [[:day :desc]] :filters [[:amount "gte" "0"]]}
            rows-sent (fn [browser]
                        (count (filter #(str/includes? % "innerHTML") @(:!payloads browser))))]
        (browser/with-page {:all grid}
          {:views {:all (into [["page" "3"]] (view->params view))}}
          (fn [browser]
            (browser/wait-until-loaded browser :all)
            (is (= (take 7 (drop 14 (expected-ids view))) (browser/ids browser :all)))
            (is (= 1 (rows-sent browser)))
            (testing "and a second address, on the same connection, one more"
              (browser/resume! browser :all [["page" "2"]])
              (is (browser/wait-for #(= (range 8 15) (browser/ids browser :all))))
              (is (= 2 (rows-sent browser)))
              (is (browser/wait-for #(= "60 rows" (browser/total browser :all)))))
            (testing "a page that does not exist becomes the last one"
              (browser/resume! browser :all [["page" "500"]])
              (is (browser/wait-for #(= (range 57 61) (browser/ids browser :all))))
              (is (browser/wait-for #(= [["page" "9"]] (browser/view browser :all)))))))))))

(deftest columns-change-without-a-query
  (databases/with-each
    (fn [datasource]
      (browser/with-page {:all (make-grid datasource)}
        {:views {:all [["columns" "price.id"] ["page" "2"]]}}
        (fn [browser]
          (browser/wait-until-loaded browser :all)
          (let [bodies (fn [] (count (filter #(str/includes? % "innerHTML")
                                             @(:!payloads browser))))
                shown (fn [] (browser/property browser :all "data-grid__columns-count"
                                               "textContent"))]
            (is (= "2 of 9" (shown)))
            (browser/send! browser {:type "data-grid/column-moved" :grid/id "all"
                                    :column "id" :before "price"})
            (browser/send! browser {:type "data-grid/column-shown" :grid/id "all"
                                    :column "ok"})
            (is (browser/wait-for #(= [["columns" "id.price.ok"] ["page" "2"]]
                                      (browser/view browser :all))))
            (is (browser/wait-for #(= "3 of 9" (shown))))
            (testing "nor for what a browser may not send"
              (doseq [event [{:type "data-grid/column-hidden" :column "taken_at"}
                             {:type "data-grid/column-shifted" :column "ok" :by 7}
                             {:type "data-grid/column-moved" :column "ok" :before "x"}]]
                (browser/send! browser (assoc event :grid/id "all"))))
            (Thread/sleep 100)
            (is (= "3 of 9" (shown)))
            (is (= 1 (bodies)))
            (is (= (range 8 15) (browser/ids browser :all)))))))))

(defn- make-link-bthread
  "Show in one grid only the rows of the region that the other is filtered by."
  []
  (b/step
   (fn [_state event]
     [nil (cond-> {:wait-where {:data-grid/part-changed {:grid/id :regions
                                                         :part :filters}}}
            (= :data-grid/part-changed (:type event))
            (assoc :request
                   #{{:type :data-grid/condition-set
                      :grid/id :all
                      :id :region
                      :value (if-let [[_in region] (:region (:value event))]
                               [:= :region region]
                               :none)}}))])))

(deftest the-host-can-limit-a-grid
  (databases/with-each
    (fn [datasource]
      (let [grid (make-grid datasource)
            !requests (atom [])]
        (browser/with-page
          {:all grid :regions grid}
          {:request {:user 7}
           :bthreads (fn [request]
                       (swap! !requests conj request)
                       {:link (make-link-bthread)})
           :views {:all [["filter.amount.gt" "3"]]}}
          (fn [browser]
            (browser/wait-until-loaded browser :all :regions)
            (is (= [{:user 7}] @!requests))
            (is (= "No rows" (browser/status browser :all)))
            (is (= "0 rows" (browser/total browser :all)))
            (is (= "60 rows" (browser/total browser :regions)))
            (testing "beside the filters of its users"
              (browser/send! browser {:type "data-grid/filter-changed"
                                      :grid/id "regions" :column "region"
                                      :field "option" :value "west"})
              (shows browser {:filters [[:region "eq" "west"] [:amount "gt" "3"]]}))
            (testing "which a link does not have"
              (is (nil? (browser/view browser :all))))
            (testing "and a browser cannot do"
              (browser/send! browser {:type :data-grid/condition-set :grid/id :all
                                      :id :region :value nil})
              (Thread/sleep 100)
              (shows browser {:filters [[:region "eq" "west"] [:amount "gt" "3"]]}))))))))

(deftest any-of-a-column-is-only-about-that-column
  (databases/with-each
    (fn [datasource]
      (let [amount [:amount :any ["lt" "0"] ["gt" "5"] ["empty"]]
            east [:region "eq" "east"]
            shown (fn [browser]
                    [(browser/total browser :all) (browser/ids browser :all)])
            expected (fn [view]
                       (let [ids (expected-ids view)]
                         [(str (count ids) " rows") (take 7 ids)]))]
        (testing "not about what the scope and the host allow"
          (browser/with-page
            {:all (grid/make-grid config {:datasource datasource
                                          :scope (constantly [:= :region "east"])})}
            {:bthreads (constantly
                        {:limit (b/scenario
                                 [{:request #{{:type :data-grid/condition-set
                                               :grid/id :all :id :ok
                                               :value [:= :ok true]}}}])})
             :views {:all (vec (view->params {:filters [amount]}))}}
            (fn [browser]
              (is (browser/wait-for
                   #(= (expected {:filters [amount east [:ok "eq" "true"]]})
                       (shown browser)))
                  (pr-str (shown browser))))))
        (testing "nor about the filters of other columns"
          (browser/with-page {:all (make-grid datasource)}
            {:views {:all (vec (view->params {:filters [amount [:name "contains" "a"]]}))}}
            (fn [browser]
              (browser/wait-until-loaded browser :all)
              (is (= (expected {:filters [amount [:name "contains" "a"]]})
                     (shown browser))))))))))
