(ns pavlov-web-data-grid.query
  "Make a view's first query, and check queries against their view.")

(defn first-query
  "The query for a user who has just opened the grid, from the view's defaults."
  [view]
  {:query/name       (:view/name view)
   :query/columns    (into []
                           (comp (remove (comp #{:optional} :visible))
                                 (map :name))
                           (:view/columns view))
   :query/search     ""
   :query/filters    {}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       (:view/default-sort view)
   :query/page       1
   :query/page-size  (:default (:view/page-size view))})

(defn- column-problem
  "What stops the user from doing `ability` with this column, or nil."
  [columns ability column-name]
  (let [column (columns column-name)]
    (cond
      (nil? column)
      {:problem :unknown-column :column column-name}

      (not (contains? (:can column) ability))
      {:problem :not-allowed :column column-name :ability ability})))

(defn- visible-column-problems
  [columns visible]
  (concat
   (for [column-name visible
         :when (not (columns column-name))]
     {:problem :unknown-column :column column-name})
   (for [{:keys [name] :as column} (vals columns)
         :when (and (= :always (:visible column))
                    (not (some #{name} visible)))]
     {:problem :cannot-be-hidden :column name})))

(defn- condition-problem
  [operators column-name [op & values]]
  (let [operator (some #(when (= op (:op %)) %) operators)]
    (cond
      (nil? operator)
      {:problem :unknown-operator :column column-name :op op}

      (not= (:arity operator) (count values))
      {:problem :wrong-arity :column column-name :op op :arity (:arity operator)})))

(defn- filter-problems
  [types columns [column-name [_any-of-or-all-of & conditions]]]
  (if-let [problem (column-problem columns :filter column-name)]
    [problem]
    (let [operators (get-in types [(:type (columns column-name)) :operators])]
      (keep #(condition-problem operators column-name %) conditions))))

(defn- aggregate-problem
  [types columns {:keys [op column]}]
  (or (column-problem columns :aggregate column)
      (when-not (some #(= op (:op %))
                      (get-in types [(:type (columns column)) :aggregates]))
        {:problem :unknown-aggregate :column column :op op})))

(defn query-problems
  "What the query asks for that its view or data source does not allow. Empty if the
  query can be run. The query must already match `pavlov-web-data-grid.schema/query`.

  This does not check the values in filters, such as whether \"tomorrow\" is a date.
  The backend does that, because it knows what each type accepts."
  [data-source view query]
  (let [types   (:data-source/types data-source)
        columns (into {} (map (juxt :name identity)) (:view/columns view))
        max-page-size (:max (:view/page-size view))]
    (distinct
     (concat
      (visible-column-problems columns (:query/columns query))
      (mapcat #(filter-problems types columns %) (:query/filters query))
      (keep #(column-problem columns :group (:column %)) (:query/group-by query))
      (keep #(aggregate-problem types columns %) (:query/aggregates query))
      (keep #(column-problem columns :sort (:column %)) (:query/sort query))
      (when (< max-page-size (:query/page-size query))
        [{:problem :page-too-large :max max-page-size}])))))
