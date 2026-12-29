(ns pavlov-data-grid.sql
  "Build a grid's SQL from its config and the parts its features announce. Names
  come only from the config, and values are always parameters."
  (:require [honey.sql :as honey]))

(defn column-name
  "The database's name for a column of the config."
  [{:keys [id column]}]
  (or column id))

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
  [{:keys [source]} query]
  (let [[text & params] (honey/format query {:quoted true})]
    ;; The source's parameters come first, because nothing before it in the
    ;; query has any.
    (into [text] (concat (rest (:sql source)) params))))

(defn- base-query
  "The first page, without any features."
  [{:keys [source columns row-key page-size]}]
  (cond-> {:select (mapv column-name columns)
           :from [(from source)]
           :limit page-size}
    (seq row-key) (assoc :order-by (vec row-key))))

(defn- apply-parts
  "Let each feature change the query, in the order of the grid's features."
  [query {:keys [config features]} parts]
  (reduce (fn [query [part change-query]]
            (if (contains? parts part)
              (change-query query (get parts part) config)
              query))
          query
          (mapcat :sql features)))

(defn- limit-to-scope
  "Add `scope`, a HoneySQL condition or nil. This comes after the features, so
  that none can leave it out."
  [{:keys [where] :as query} scope]
  (cond-> query
    scope (assoc :where (if where [:and scope where] scope))))

(defn- compiled
  [{:keys [config] :as grid} scope parts]
  (-> (base-query config)
      (apply-parts grid parts)
      (limit-to-scope scope)))

(defn page-query
  "The query for a page, with one row more than it shows. If that row exists,
  there is another page. Return `{:query [sql & params] :limit limit}`, in which
  `:limit` is the number of rows to show."
  [grid scope parts]
  (let [query (compiled grid scope parts)]
    {:query (render (:config grid) (update query :limit inc))
     :limit (:limit query)}))

(defn count-query
  "The number of rows on all pages, as `[sql & params]`."
  [grid scope parts]
  (render (:config grid)
          (-> (compiled grid scope parts)
              (assoc :select [[[:count :*] :total]])
              (dissoc :order-by :limit :offset))))

(defn columns-query
  "A query that has every column of `source` and no rows."
  [source]
  (render {:source source}
          {:select [:*] :from [(from source)] :where [:= [:inline 1] [:inline 0]]}))
