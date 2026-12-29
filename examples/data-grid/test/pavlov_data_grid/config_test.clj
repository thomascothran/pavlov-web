(ns pavlov-data-grid.config-test
  "A mistake in a config is found when the app starts, with a message that says
  where it is."
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.features.paging :as paging]
            [pavlov-data-grid.grid :as grid]))

(def ^:private config
  {:label "Things"
   :source {:table :things}
   :row-key [:id]
   :columns [{:id :id :label "ID"}
             {:id :thing :column :thing_name :label "Name"}]})

(deftest defaults-and-column-types-are-filled-in
  (databases/with-each
    (fn [datasource]
      (let [make (fn [changes]
                   (:config (grid/make-grid (merge config changes)
                                            {:datasource datasource})))]
        (is (= {:page-size 50 :page-sizes [25 50 100] :count :exact :timeout-seconds 10}
               (select-keys (make {}) [:page-size :page-sizes :count :timeout-seconds])))
        (is (= 5 (:page-size (make {:page-size 5}))))
        (is (= [[:a :integer] [:b :decimal] [:c :text] [:d :date] [:e :timestamp]
                [:f :boolean]]
               (map (juxt :id :type)
                    (:columns (make {:row-key [:a]
                                     :source {:sql ["select 1 as a, 1.5 as b, 'x' as c,
                                                     current_date as d,
                                                     current_timestamp as e, true as f
                                                     where 1 = ?" 1]}
                                     :columns (mapv #(hash-map :id % :label (name %))
                                                    [:a :b :c :d :e :f])})))))))))

(deftest mistakes-throw
  (databases/with-each
    (fn [datasource]
      (let [message (fn [changes]
                      (try
                        (grid/make-grid (merge config changes) {:datasource datasource})
                        nil
                        (catch Exception error
                          (ex-message error))))]
        (is (nil? (message {})))
        (is (nil? (message {:columns [{:id :id :label "ID" :options [1 2]
                                       :filter #{:in :not-in :empty :not-empty}
                                       :max-conditions 2}
                                      {:id :thing :column :thing_name :label "Name"
                                       :options ["thing 1"] :filter #{:not= :empty}}]})))
        (are [expected changes] (re-find expected (str (message changes)))
          #"no column \"nme\". It has \"id\", \"thing_name\""
          {:columns [{:id :nme :label "Name"}]}

          #"no column \"key\""
          {:row-key [:key]}

          #":page-sise \[\"disallowed key\"\]"
          {:page-sise 10}

          #":sortable \[\"disallowed key\"\]"
          {:columns [{:id :id :label "ID" :sortable true}]}

          #"different :id for each column"
          {:columns [{:id :id :label "ID"} {:id :id :label "Again"}]}

          #":page-size"
          {:page-size 0}

          #":label \[\"missing required key\"\]"
          {:columns [{:id :id}]}

          #"no_such_table"
          {:source {:table :no_such_table}}

          #"only letters, digits, - and _"
          {:columns [{:id :a.b :column :id :label "ID"}]}

          #":sort names :id, which is not a column with :sort\? true"
          {:sort [[:id :asc]]}

          #":sort names a column twice"
          {:sort [[:id :asc] [:id :desc]]
           :columns [{:id :id :label "ID" :sort? true}]}

          #":id is of the type :integer, which cannot have the filter :contains"
          {:columns [{:id :id :label "ID" :filter #{:= :contains}}]}

          #":id has the filter :in, which needs :options"
          {:columns [{:id :id :label "ID" :filter #{:in}}]}

          #":id has :options but no :filter"
          {:columns [{:id :id :label "ID" :options [1]}]}

          #":id has :options, so its :filter needs"
          {:columns [{:id :id :label "ID" :filter #{:in :>} :options [1]}]}

          #":id has :options, so its :filter needs"
          {:columns [{:id :id :label "ID" :filter #{:in :=} :options [1]}]}

          #":id has :options, so its :filter needs"
          {:columns [{:id :id :label "ID" :filter #{:empty} :options [1]}]}

          #":id has the filter :not-in, which needs :options"
          {:columns [{:id :id :label "ID" :filter #{:not-in}}]}

          #":id is of the type :integer, which cannot have the filter :not-contains"
          {:columns [{:id :id :label "ID" :filter #{:not-contains}}]}

          #":id has :max-conditions but no :filter"
          {:columns [{:id :id :label "ID" :max-conditions 2}]}

          #":max-conditions"
          {:columns [{:id :id :label "ID" :filter #{:=} :max-conditions 0}]}

          #":id has :options that are not of its type, :integer"
          {:columns [{:id :id :label "ID" :filter #{:in} :options [1 "two"]}]}

          #":thing is of the type :text, which cannot have the aggregate :min"
          {:columns [{:id :thing :column :thing_name :label "Name" :aggregates [:min]}]}

          #"every column is :hidden\?"
          {:columns [{:id :id :label "ID" :hidden? true}]}

          #":max-group-depth"
          {:max-group-depth 0}

          #":max-open-groups is 1, but 2 groups can be open inside each other"
          {:max-open-groups 1
           :columns [{:id :id :label "ID" :group? true}
                     {:id :thing :column :thing_name :label "Name" :group? true}]}

          #":filter .*should be"
          {:columns [{:id :id :label "ID" :filter #{:like}}]})))))

(deftest features-may-not-share-names
  (databases/with-each
    (fn [datasource]
      (let [message (fn [feature]
                      (try
                        (grid/make-grid config {:datasource datasource
                                                :features [paging/feature feature]})
                        nil
                        (catch Exception error
                          (ex-message error))))]
        (testing "a new feature needs no change to the others"
          (is (nil? (message {:id :new :sql {:new (fn [query _ _] query)}}))))
        (are [expected feature] (= (str "Two features of the grid \"Things\" have the "
                                        expected)
                                   (message feature))
          "ID :paging" {:id :paging}
          "part :page" {:id :new :sql {:page identity}}
          "bthread :query" {:id :new :bthreads (constantly {:query {}})}
          "client event :data-grid/page-requested"
          {:id :new
           :client-events (constantly {:data-grid/page-requested []})})))))

(deftest a-grid-id-must-suit-html
  (is (grid/make-page {:grids {:order-lines {}}}))
  (doseq [id [:a/b "a" (keyword "a\"b") (keyword "a b")]]
    (is (thrown-with-msg? Exception #"A grid's ID" (grid/make-page {:grids {id {}}})))))
