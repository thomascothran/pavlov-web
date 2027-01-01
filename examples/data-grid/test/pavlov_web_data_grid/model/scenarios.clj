(ns pavlov-web-data-grid.model.scenarios
  "What the grid should be able to do. Each scenario only watches the events that the
  grid, the user and the database request. When it has seen the whole story, it requests a
  completion event, so the model check can prove that the story is possible.

  None of these are environment bthreads. Those are in `model.environment`, and they send
  the user's clicks and the results of queries.

  Each bthread has the same name as its completion event."
  (:require [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-views :as example-views]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-first-load
  "The page opens, and the tasks appear."
  []
  (b/scenario
   [{:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted {:grid/id    "my-tasks"
                                         :request-id 1
                                         :query      example-queries/normal}}}
    {:wait-where {:grid/run-query! {:grid/id    "my-tasks"
                                    :request-id 1
                                    :view       example-views/tasks
                                    :query      example-queries/normal}}}
    {:wait-where {:grid/query-succeeded {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::first-load-completed}}}]))

(defn- make-two-grids-on-one-page
  "Both grids are on request 1. The second one is answered first."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/query-submitted {:grid/id "all-projects" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "all-projects" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#all-projects .rows"]]}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::two-grids-on-one-page-completed}}}]))

(defn- make-old-answer-comes-first
  "The user sends again before the first answer arrives."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::old-answer-comes-first-completed}}}]))

(defn- make-old-answer-comes-last
  "The first query is so slow that the second one is answered before it."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:request #{{:type ::old-answer-comes-last-completed}}}]))

(defn- make-query-rejected
  "The query asks for a column that the view does not have."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "asks-for-password"}}}
    {:wait-where {:grid/query-rejected
                  {:grid/id    "asks-for-password"
                   :request-id 1
                   :problems   [{:problem :unknown-column :column :password}]}}}
    {:request #{{:type ::query-rejected-completed}}}]))

;; ---------------------------------------------------------------------------
;; Sorting. The tasks grid starts sorted by due date, ascending.

(defn- make-sort-by-another-column
  "The page has loaded. The user clicks Title, which is added after the due date, and the
  newly sorted tasks replace the old ones."
  []
  (b/scenario
   [{:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :title}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      (assoc example-queries/normal
                                      :query/sort [{:column :due :direction :asc}
                                                   {:column :title :direction :asc}])}}}
    {:wait-where {:grid/run-query!
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      {:query/sort [{:column :due :direction :asc}
                                             {:column :title :direction :asc}]}}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::sort-by-another-column-completed}}}]))

(defn- make-reverse-the-sort
  "The user clicks Due, which is already ascending."
  []
  (b/scenario
   [{:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id "my-tasks"
                   :query   {:query/sort [{:column :due :direction :desc}]}}}}
    {:request #{{:type ::reverse-the-sort-completed}}}]))

(defn- make-stop-sorting
  "The user clicks Due twice: descending, then not sorted."
  []
  (b/scenario
   [{:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id "my-tasks" :query {:query/sort []}}}}
    {:request #{{:type ::stop-sorting-completed}}}]))

(defn- make-reverse-the-first-of-two-sorts
  "The user adds Title, then clicks Due. Due is reversed, and still comes first."
  []
  (b/scenario
   [{:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :title}}}
    {:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id "my-tasks"
                   :query   {:query/sort [{:column :due :direction :desc}
                                          {:column :title :direction :asc}]}}}}
    {:request #{{:type ::reverse-the-first-of-two-sorts-completed}}}]))

(defn- make-stop-sorting-by-the-first-of-two
  "The user adds Title, then clicks Due twice. Only Title is left. All three clicks go in
  one request."
  []
  (b/scenario
   [{:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :title}}}
    {:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 1
                   :query      {:query/sort [{:column :title :direction :asc}]}}}}
    {:request #{{:type ::stop-sorting-by-the-first-of-two-completed}}}]))

;; ---------------------------------------------------------------------------
;; Pages

(defn- make-change-page
  "The page has loaded. The user goes to page 3, and its tasks replace the old ones."
  []
  (b/scenario
   [{:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/page-selected {:grid/id "my-tasks" :page 3}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      (assoc example-queries/normal :query/page 3)}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::change-page-completed}}}]))

(defn- make-sorting-goes-back-to-page-1
  "The user is looking at page 3, and clicks Title. Page 3 of the new order would be
  unrelated tasks, so they see page 1."
  []
  (b/scenario
   [{:wait-where {:grid/page-selected {:grid/id "my-tasks" :page 3}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id "my-tasks" :request-id 1 :query {:query/page 3}}}}
    {:wait-where {:grid/sort-toggled {:grid/id "my-tasks" :column :title}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      {:query/page 1
                                :query/sort [{:column :due :direction :asc}
                                             {:column :title :direction :asc}]}}}}
    {:request #{{:type ::sorting-goes-back-to-page-1-completed}}}]))

;; ---------------------------------------------------------------------------
;; Filters. The tasks grid starts with none.
;;
;; A map in `:wait-where` also matches a query that has more filters than it lists. So
;; the scenarios that remove a filter compare the whole query with `:=`.

(defn- make-filter-a-column
  "The page has loaded. The user asks for open tasks, and they replace the old ones."
  []
  (b/scenario
   [{:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/filter-set {:grid/id "my-tasks"
                                    :column  :status
                                    :filter  [:any-of [:= "open"]]}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      (assoc example-queries/normal
                                      :query/filters {:status [:any-of [:= "open"]]})}}}
    {:wait-where {:grid/run-query!
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      {:query/filters {:status [:any-of [:= "open"]]}}}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::filter-a-column-completed}}}]))

(defn- make-replace-a-filter
  "The user asks for open tasks, then for blocked ones. Only blocked is left."
  []
  (b/scenario
   [{:wait-where {:grid/filter-set {:grid/id "my-tasks"
                                    :column  :status
                                    :filter  [:any-of [:= "open"]]}}}
    {:wait-where {:grid/filter-set {:grid/id "my-tasks"
                                    :column  :status
                                    :filter  [:any-of [:= "blocked"]]}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id "my-tasks"
                   :query   {:query/filters {:status [:any-of [:= "blocked"]]}}}}}
    {:request #{{:type ::replace-a-filter-completed}}}]))

(defn- make-filter-two-columns
  "The user asks for open tasks that are due in January. Both go in one request."
  []
  (b/scenario
   [{:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :status}}}
    {:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 1
                   :query      {:query/filters
                                {:status [:any-of [:= "open"]]
                                 :due    [:all-of
                                          [:>= "2027-01-01"]
                                          [:< "2027-02-01"]]}}}}}
    {:request #{{:type ::filter-two-columns-completed}}}]))

(defn- make-clear-one-of-two-filters
  "The user filters by status and due date, then clears the status. The due date stays."
  []
  (b/scenario
   [{:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :status}}}
    {:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/filter-cleared {:grid/id "my-tasks" :column :status}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  [:and
                   {:grid/id "my-tasks"}
                   [:at [:query]
                    [:= (assoc example-queries/normal
                               :query/filters {:due [:all-of
                                                     [:>= "2027-01-01"]
                                                     [:< "2027-02-01"]]})]]]}}
    {:request #{{:type ::clear-one-of-two-filters-completed}}}]))

(defn- make-clear-all-filters
  "The user is looking at the open tasks that are due in January, and clears both filters
  at once. The filtered query is sent first, because a query whose filters were cleared
  looks the same as one that never had any."
  []
  (b/scenario
   [{:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :status}}}
    {:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :due}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 1
                   :query      {:query/filters
                                {:status [:any-of [:= "open"]]
                                 :due    [:all-of
                                          [:>= "2027-01-01"]
                                          [:< "2027-02-01"]]}}}}}
    {:wait-where {:grid/all-filters-cleared {:grid/id "my-tasks"}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  [:and
                   {:grid/id "my-tasks" :request-id 2}
                   [:at [:query] [:= example-queries/normal]]]}}
    {:request #{{:type ::clear-all-filters-completed}}}]))

(defn- make-filtering-goes-back-to-page-1
  "The user is looking at page 3, and asks for open tasks. There may be only one page of
  them, so they see page 1."
  []
  (b/scenario
   [{:wait-where {:grid/page-selected {:grid/id "my-tasks" :page 3}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id "my-tasks" :request-id 1 :query {:query/page 3}}}}
    {:wait-where {:grid/filter-set {:grid/id "my-tasks" :column :status}}}
    {:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted
                  {:grid/id    "my-tasks"
                   :request-id 2
                   :query      {:query/page    1
                                :query/filters {:status [:any-of [:= "open"]]}}}}}
    {:request #{{:type ::filtering-goes-back-to-page-1-completed}}}]))

(defn make-bthreads
  []
  {::first-load-completed             (make-first-load)
   ::two-grids-on-one-page-completed  (make-two-grids-on-one-page)
   ::old-answer-comes-first-completed (make-old-answer-comes-first)
   ::old-answer-comes-last-completed  (make-old-answer-comes-last)
   ::query-rejected-completed         (make-query-rejected)

   ::sort-by-another-column-completed           (make-sort-by-another-column)
   ::reverse-the-sort-completed                 (make-reverse-the-sort)
   ::stop-sorting-completed                     (make-stop-sorting)
   ::reverse-the-first-of-two-sorts-completed   (make-reverse-the-first-of-two-sorts)
   ::stop-sorting-by-the-first-of-two-completed (make-stop-sorting-by-the-first-of-two)

   ::change-page-completed                 (make-change-page)
   ::sorting-goes-back-to-page-1-completed (make-sorting-goes-back-to-page-1)

   ::filter-a-column-completed               (make-filter-a-column)
   ::replace-a-filter-completed              (make-replace-a-filter)
   ::filter-two-columns-completed            (make-filter-two-columns)
   ::clear-one-of-two-filters-completed      (make-clear-one-of-two-filters)
   ::clear-all-filters-completed             (make-clear-all-filters)
   ::filtering-goes-back-to-page-1-completed (make-filtering-goes-back-to-page-1)})
