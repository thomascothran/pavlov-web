(ns pavlov-web-data-grid.example-queries
  "Example queries, for use in tests and as documentation of the query model.

  A query says what the grid is showing. The client holds it, and sends all of it
  with every request. Each backend translates it into its own query language.

  Every query has every key. A part that is not in use is empty, not missing.")

;; What a user sees when they first open the tasks grid. The columns, sort and page
;; size are the defaults from the view. See `pavlov-web-data-grid.example-views`.
(def normal
  {;; Which table or view the grid is showing.
   :query/name       :tasks
   ;; The visible columns, from left to right.
   :query/columns    [:title :project :status :due]
   ;; The text in the global search box.
   :query/search     ""
   ;; A map from a column to its filter. See `filtered`.
   :query/filters    {}
   ;; The columns to group rows by, outermost first. See `grouped`.
   :query/group-by   []
   ;; Values to calculate from the rows, such as a total. See `aggregated`.
   :query/aggregates []
   ;; The groups whose rows are hidden. See `collapsed`.
   :query/collapsed  []
   ;; The columns to sort by, most important first. See `sorted`.
   :query/sort       [{:column :due :direction :asc}]
   ;; Pages start at 1.
   :query/page       1
   :query/page-size  25})

;; The same grid can show another table or view, which has its own columns.
(def another-view
  {:query/name       :projects
   :query/columns    [:name :owner]
   :query/search     ""
   :query/filters    {}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       [{:column :name :direction :asc}]
   :query/page       1
   :query/page-size  25})

;; The user hid the project column, added the estimate, and moved the due date to
;; the front.
(def columns-changed
  {:query/name       :tasks
   :query/columns    [:due :title :status :estimate]
   :query/search     ""
   :query/filters    {}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; The user typed "launch" in the global search box. Each backend decides which
;; columns to search and what counts as a match.
(def searched
  {:query/name       :tasks
   :query/columns    [:title :project :status :due]
   :query/search     "launch"
   :query/filters    {}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; Soonest due date first. Tasks due on the same day are sorted by estimate, with
;; the largest first.
(def sorted
  {:query/name       :tasks
   :query/columns    [:title :project :status :due :estimate]
   :query/search     ""
   :query/filters    {}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       [{:column :due :direction :asc}
                      {:column :estimate :direction :desc}]
   :query/page       1
   :query/page-size  25})

;; Tasks that are open or blocked, and are due in January.
;;
;; A filter starts with `:any-of` or `:all-of`, followed by its conditions. Each
;; condition is an operator and a value. A row must match the filter of every
;; column in the map. Dates are ISO strings.
(def filtered
  {:query/name       :tasks
   :query/columns    [:title :project :status :due]
   :query/search     ""
   :query/filters    {:status [:any-of [:= "open"] [:= "blocked"]]
                      :due    [:all-of [:>= "2027-01-01"] [:< "2027-02-01"]]}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; Tasks that are neither done nor cancelled. "Not" is an operator, so this needs
;; `:all-of`. With `:any-of` every status would match, because a done task is not
;; cancelled.
(def filtered-by-exclusion
  {:query/name       :tasks
   :query/columns    [:title :project :status :due]
   :query/search     ""
   :query/filters    {:status [:all-of [:not= "done"] [:not= "cancelled"]]}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; The user filtered by status, then hid the status column. The filter still
;; applies, even though `:status` is not in `:query/columns`.
(def filtered-by-hidden-column
  {:query/name       :tasks
   :query/columns    [:title :project :due]
   :query/search     ""
   :query/filters    {:status [:any-of [:= "open"]]}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; Tasks under project headings. Each grouping is a map, so that options can be
;; added later, such as grouping dates by month.
;;
;; The page size counts tasks, not projects.
(def grouped
  {:query/name       :tasks
   :query/columns    [:title :status :due]
   :query/search     ""
   :query/filters    {}
   :query/group-by   [{:column :project}]
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; Tasks under status headings, which are under project headings:
;;
;;   Website redesign
;;     open
;;       Write copy
;;     done
;;       Choose a host
(def grouped-by-two-columns
  {:query/name       :tasks
   :query/columns    [:title :due]
   :query/search     ""
   :query/filters    {}
   :query/group-by   [{:column :project}
                      {:column :status}]
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; The whole Mobile app project is collapsed. In Website redesign, only the open
;; tasks are.
;;
;; A collapsed group is a path: one value for each grouping, outermost first. The
;; path is needed because both projects have an "open" group.
;;
;; Backends ignore this. It tells the server which groups to draw collapsed.
(def collapsed
  {:query/name       :tasks
   :query/columns    [:title :due]
   :query/search     ""
   :query/filters    {}
   :query/group-by   [{:column :project}
                      {:column :status}]
   :query/aggregates []
   :query/collapsed  [["Mobile app"]
                      ["Website redesign" "open"]]
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; The latest due date and the total estimate. Without grouping, they cover every
;; matching task, not only the tasks on this page.
(def aggregated
  {:query/name       :tasks
   :query/columns    [:title :project :due :estimate]
   :query/search     ""
   :query/filters    {}
   :query/group-by   []
   :query/aggregates [{:op :max :column :due}
                      {:op :sum :column :estimate}]
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; The total estimate for each status in a project, for each project, and for
;; every matching task.
(def grouped-and-aggregated
  {:query/name       :tasks
   :query/columns    [:title :due :estimate]
   :query/search     ""
   :query/filters    {}
   :query/group-by   [{:column :project}
                      {:column :status}]
   :query/aggregates [{:op :sum :column :estimate}]
   :query/collapsed  []
   :query/sort       []
   :query/page       1
   :query/page-size  25})

;; Tasks 101 to 150.
(def later-page
  {:query/name       :tasks
   :query/columns    [:title :project :status :due]
   :query/search     ""
   :query/filters    {}
   :query/group-by   []
   :query/aggregates []
   :query/collapsed  []
   :query/sort       []
   :query/page       3
   :query/page-size  50})

;; Everything at once.
(def everything
  {:query/name       :tasks
   :query/columns    [:title :due :estimate]
   :query/search     "launch"
   :query/filters    {:status [:any-of [:= "open"] [:= "blocked"]]
                      :due    [:all-of [:>= "2027-01-01"] [:< "2027-02-01"]]}
   :query/group-by   [{:column :project}
                      {:column :status}]
   :query/aggregates [{:op :max :column :due}
                      {:op :sum :column :estimate}]
   :query/collapsed  [["Website redesign" "open"]]
   :query/sort       [{:column :due :direction :asc}]
   :query/page       2
   :query/page-size  50})

;; Every example, for tests that should pass for any query.
(def all
  {:normal                    normal
   :another-view              another-view
   :columns-changed           columns-changed
   :searched                  searched
   :sorted                    sorted
   :filtered                  filtered
   :filtered-by-exclusion     filtered-by-exclusion
   :filtered-by-hidden-column filtered-by-hidden-column
   :grouped                   grouped
   :grouped-by-two-columns    grouped-by-two-columns
   :collapsed                 collapsed
   :aggregated                aggregated
   :grouped-and-aggregated    grouped-and-aggregated
   :later-page                later-page
   :everything                everything})
