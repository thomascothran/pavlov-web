(ns pavlov-web-data-grid.example-results
  "Example results, for use in tests and as documentation of the result model.

  A result is what a backend sends back after it runs a query. It has the same
  shape for every backend, so the code that draws it does not know which database
  was used.

  Each result here answers the query of the same name in
  `pavlov-web-data-grid.example-queries`.")

;; The first tasks, with no grouping or aggregates.
(def normal
  {;; One map for each row, in the order the user sees them. A row has its ID and the
   ;; visible columns. Dates are ISO strings, as they are in queries.
   :result/rows
   [{:id 1 :title "Write copy" :project "Website redesign" :status "open" :due "2027-01-15"}
    {:id 2 :title "Choose a host" :project "Website redesign" :status "done" :due "2027-02-10"}
    ;; This task has no due date. The value is nil, and the key is still there.
    {:id 3 :title "Fix login" :project "Mobile app" :status "open" :due nil}]
   ;; How many rows match the query, on all pages.
   :result/total      3
   ;; The calculated values. See `aggregated`.
   :result/aggregates []})

(def another-view
  {:result/rows       [{:id 1 :name "Mobile app" :owner "Ana"}
                       {:id 2 :name "Website redesign" :owner "Sam"}]
   :result/total      2
   :result/aggregates []})

;; No task matches the search.
(def searched
  {:result/rows       []
   :result/total      0
   :result/aggregates []})

;; The rows are still a plain list. The backend puts each project's tasks next to
;; each other, and the drawing code adds a heading when the project changes.
;;
;; A row also has the columns it is grouped by, even if they are not visible.
(def grouped
  {:result/rows
   [{:id 3 :project "Mobile app" :title "Fix login" :status "open" :due "2027-01-20"}
    {:id 1 :project "Website redesign" :title "Write copy" :status "open" :due "2027-01-15"}
    {:id 2 :project "Website redesign" :title "Choose a host" :status "done" :due "2027-02-10"}]
   :result/total      3
   :result/aggregates []})

;; In order of project, then status:
;;
;;   Mobile app
;;     open
;;       Fix login
;;   Website redesign
;;     done
;;       Choose a host
;;     open
;;       Write copy
;;       Pick fonts
(def grouped-by-two-columns
  {:result/rows
   [{:id 3 :project "Mobile app" :status "open" :title "Fix login" :due "2027-01-20"}
    {:id 2 :project "Website redesign" :status "done" :title "Choose a host" :due "2027-02-10"}
    {:id 1 :project "Website redesign" :status "open" :title "Write copy" :due "2027-01-15"}
    {:id 4 :project "Website redesign" :status "open" :title "Pick fonts" :due "2027-01-18"}]
   :result/total      4
   :result/aggregates []})

;; The query asked for the latest due date, then the total estimate.
;;
;; Each aggregate is a pair: a path to a group, and the group's values in the order
;; the query asked for them. The empty path means every matching row.
(def aggregated
  {:result/rows
   [{:id 1 :title "Write copy" :project "Website redesign" :due "2027-01-15" :estimate 5}
    {:id 2 :title "Choose a host" :project "Website redesign" :due "2027-02-10" :estimate 2}
    {:id 3 :title "Fix login" :project "Mobile app" :due "2027-01-20" :estimate 8}]
   :result/total      3
   :result/aggregates [[[] ["2027-02-10" 15]]]})

;; The total estimate for every matching task, each project, and each status in a
;; project. A path is the same as in `:query/collapsed`.
(def grouped-and-aggregated
  {:result/rows
   [{:id 3 :project "Mobile app" :status "open" :title "Fix login" :due "2027-01-20" :estimate 8}
    {:id 2 :project "Website redesign" :status "done" :title "Choose a host" :due "2027-02-10" :estimate 2}
    {:id 1 :project "Website redesign" :status "open" :title "Write copy" :due "2027-01-15" :estimate 5}
    {:id 4 :project "Website redesign" :status "open" :title "Pick fonts" :due "2027-01-18" :estimate 3}]
   :result/total 4
   :result/aggregates
   [[[]                          [18]]
    [["Mobile app"]              [8]]
    [["Mobile app" "open"]       [8]]
    [["Website redesign"]        [10]]
    [["Website redesign" "done"] [2]]
    [["Website redesign" "open"] [8]]]})

;; Page 3 of 103 tasks, with 50 on a page, so only the last 3 are left.
(def later-page
  {:result/rows
   [{:id 101 :title "Test signup" :project "Mobile app" :status "open" :due "2027-03-01"}
    {:id 102 :title "Write FAQ" :project "Website redesign" :status "open" :due "2027-03-02"}
    {:id 103 :title "Archive old site" :project "Website redesign" :status "open" :due "2027-03-05"}]
   :result/total      103
   :result/aggregates []})

;; Everything at once. This is page 2, and the group started on page 1.
;;
;; There are aggregates only for groups with a row on this page. They cover the whole
;; group, so the estimates add up to more than the 8 shown here.
(def everything
  {:result/rows
   [{:id 51 :project "Website redesign" :status "open" :title "Plan launch party" :due "2027-01-28" :estimate 3}
    {:id 52 :project "Website redesign" :status "open" :title "Send launch email" :due "2027-01-29" :estimate 5}]
   :result/total 52
   :result/aggregates
   [[[]                          ["2027-01-30" 160]]
    [["Website redesign"]        ["2027-01-29" 45]]
    [["Website redesign" "open"] ["2027-01-29" 30]]]})

;; Every example, under the name of the query it answers.
(def all
  {:normal                 normal
   :another-view           another-view
   :searched               searched
   :grouped                grouped
   :grouped-by-two-columns grouped-by-two-columns
   :aggregated             aggregated
   :grouped-and-aggregated grouped-and-aggregated
   :later-page             later-page
   :everything             everything})
