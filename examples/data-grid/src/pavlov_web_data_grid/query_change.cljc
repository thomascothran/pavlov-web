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

(defn- first-page
  "Go back to page 1, after a change to which rows there are or the order they are in. The
  old page number means nothing in the new list."
  [query]
  (assoc query :query/page 1))

(defn change-query
  "The query after `event`. Events that do not change the query leave it as it was."
  [query event]
  (case (:type event)
    :grid/sort-toggled
    (first-page (update query :query/sort toggle-sort (:column event)))

    ;; A new filter replaces the one its column had.
    :grid/filter-set
    (first-page (assoc-in query [:query/filters (:column event)] (:filter event)))

    :grid/filter-cleared
    (first-page (update query :query/filters dissoc (:column event)))

    :grid/all-filters-cleared
    (first-page (assoc query :query/filters {}))

    :grid/page-selected
    (assoc query :query/page (:page event))

    query))
