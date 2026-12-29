(ns pavlov-data-grid.sql
  "Build a grid's SQL from its config and the parts its features announce. Names
  come only from the config, and values are always parameters."
  (:require [clojure.string :as str]
            [honey.sql :as honey]
            [pavlov-data-grid.view :as view]))

(def default-dialect
  "What differs between databases. This suits DuckDB and PostgreSQL.

  - `:format` has the options for `honey.sql/format`
  - `:order-by` takes a HoneySQL expression and `:asc` or `:desc`, and returns an
    `:order-by` item that puts empty values last
  - `:contains` takes a HoneySQL expression and a text, and returns a condition
    that ignores case
  - `:as-text` takes a HoneySQL expression of any type, and returns its text"
  {:format {:quoted true}
   :order-by (fn [expression direction]
               [expression ({:asc :asc-nulls-last :desc :desc-nulls-last} direction)])
   :contains (fn [expression text]
               (let [escaped (str/replace text #"[!%_]" "!$0")]
                 [:ilike expression [:escape (str "%" escaped "%") [:inline "!"]]]))
   :as-text (fn [expression]
              [:cast expression :varchar])})

(defn- from
  "The source as a HoneySQL `from` item."
  [{:keys [table sql]}]
  (cond
    ;; The line break ends a comment on the last line of the source, which would
    ;; otherwise hide the closing bracket.
    sql [[:raw (str "(" (first sql) "\n)")] :src]
    (vector? table) [(into [:.] table) :src]
    :else [table :src]))

(defn- render
  "Return `[sql & params]`."
  [{:keys [config dialect]} query]
  (let [[text & params] (honey/format query (:format dialect))]
    ;; The source's parameters come first, because nothing before it in the
    ;; query has any.
    (into [text] (concat (rest (get-in config [:source :sql])) params))))

(defn selected
  "What a page's query reads, as `[[key column-name]]`: the grid's columns by their
  IDs, and then the source's columns that only custom cells need."
  [{:keys [config cells]}]
  (let [columns (mapv (juxt :id view/column-name) (:columns config))]
    (into columns
          (comp (mapcat :needs)
                (remove (set (map first columns)))
                (distinct)
                (map (juxt identity identity)))
          (vals cells))))

(defn- base-query
  "The first page, without any features. `:result` is not SQL. It says what the rows
  are: `:keys` names the values of a row, and `:group-by` is the column whose groups
  they are, if they are groups."
  [{{:keys [source row-key page-size]} :config :as grid}]
  (cond-> {:result {:keys (mapv first (selected grid))}
           :select (mapv second (selected grid))
           :from [(from source)]
           :limit page-size}
    (seq row-key) (assoc :order-by (mapv vector row-key))))

(defn- apply-parts
  "Let each feature change the query, in the order of the grid's features. They
  find the dialect in the config that they get."
  [query {:keys [config dialect features]} parts]
  (let [config (assoc config :dialect dialect)]
    (reduce (fn [query [part change-query]]
              (if (contains? parts part)
                (change-query query (get parts part) config)
                query))
            query
            (mapcat :sql features))))

(defn- compiled
  [grid scope parts]
  (-> (base-query grid)
      (apply-parts grid parts)
      ;; After the features, so that none can leave it out.
      (view/add-condition scope)))

(defn page-query
  "The query for a page, with one row more than it shows. If that row exists,
  there is another page. Return `{:query [sql & params] :limit limit :result result}`,
  in which `:limit` is the number of rows to show. See `base-query` for the result."
  [grid scope parts]
  (let [{:keys [limit result] :as query} (compiled grid scope parts)]
    {:query (render grid (-> query (dissoc :result) (update :limit inc)))
     :limit limit
     :result result}))

(defn count-query
  "The number of rows on all pages, or of groups if the rows are groups. Return
  `{:query [sql & params] :result result}`."
  [grid scope parts]
  (let [{:keys [result group-by] :as query} (compiled grid scope parts)
        query (dissoc query :result :order-by :limit :offset)
        total [[[:count :*] :total]]]
    {:query (render grid
                    (if group-by
                      {:select total
                       :from [[(assoc query :select [[[:inline 1] :one]])
                               :data_grid_groups]]}
                      (assoc query :select total)))
     :result result}))

(defn columns-query
  "A query that has every column of the source and no rows. `grid` needs only a
  config and a dialect."
  [grid]
  (render grid {:select [:*]
                :from [(from (get-in grid [:config :source]))]
                :where [:= [:inline 1] [:inline 0]]}))
