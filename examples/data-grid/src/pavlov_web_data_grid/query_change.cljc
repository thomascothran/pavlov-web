(ns pavlov-web-data-grid.query-change
  "What each of the user's changes does to the query. These are plain functions, and the
  client's bthreads decide when to use them.")

(defn- toggle-sort
  "Sort by a new column after those already sorted. Clicking the same column again
  reverses it, and then stops sorting by it."
  [sorts column]
  (let [this-column? #(= column (:column %))]
    (case (:direction (first (filter this-column? sorts)))
      :asc  (mapv #(if (this-column? %) (assoc % :direction :desc) %) sorts)
      :desc (into [] (remove this-column?) sorts)
      (conj sorts {:column column :direction :asc}))))

(defn change-query
  "The query after `event`. Events that do not change the query leave it as it was."
  [query event]
  (case (:type event)
    ;; The old page number means nothing in the new order.
    :grid/sort-toggled  (-> query
                            (update :query/sort toggle-sort (:column event))
                            (assoc :query/page 1))
    :grid/page-selected (assoc query :query/page (:page event))
    query))
