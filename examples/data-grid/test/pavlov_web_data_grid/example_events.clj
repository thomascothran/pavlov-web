(ns pavlov-web-data-grid.example-events
  "Example events, for use in tests and as documentation. They are in the order they
  happen, from a click to the drawn rows.

  A page can have several grids, so every event has a `:grid/id`. Two grids can show
  the same view: here, \"my-tasks\" could sit beside \"team-tasks\"."
  (:require [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-results :as example-results]
            [pavlov-web-data-grid.example-views :as example-views]))

;; ---------------------------------------------------------------------------
;; The user changes the query
;;
;; These stay in the browser, which updates the query it holds. None of them sends
;; anything. That is what `send` is for.

;; The user clicked the Due heading. The event does not say what the new sort is. A
;; bthread decides that, because it knows the current sort.
(def sort-toggled
  {:type :grid/sort-toggled :grid/id "my-tasks" :column :due})

;; The status must be open or blocked. This replaces any filter the column had.
(def filter-set
  {:type    :grid/filter-set
   :grid/id "my-tasks"
   :column  :status
   :filter  [:any-of [:= "open"] [:= "blocked"]]})

(def filter-cleared
  {:type :grid/filter-cleared :grid/id "my-tasks" :column :status})

(def all-filters-cleared
  {:type :grid/all-filters-cleared :grid/id "my-tasks"})

;; The text now in the global search box. It is empty when the user clears the box.
(def search-changed
  {:type :grid/search-changed :grid/id "my-tasks" :text "launch"})

(def column-shown
  {:type :grid/column-shown :grid/id "my-tasks" :column :estimate})

(def column-hidden
  {:type :grid/column-hidden :grid/id "my-tasks" :column :project})

;; The user dragged Due to the front. Positions start at 0, and count only the
;; visible columns.
(def column-moved
  {:type :grid/column-moved :grid/id "my-tasks" :column :due :position 0})

;; Group by project, then status. An empty vector stops grouping.
(def grouping-set
  {:type     :grid/grouping-set
   :grid/id  "my-tasks"
   :group-by [{:column :project} {:column :status}]})

;; Show the latest due date. An empty vector removes every aggregate.
(def aggregates-set
  {:type       :grid/aggregates-set
   :grid/id    "my-tasks"
   :aggregates [{:op :max :column :due}]})

;; The user collapsed the open tasks in Website redesign, or expanded them if they
;; were collapsed.
(def group-toggled
  {:type :grid/group-toggled :grid/id "my-tasks" :path ["Website redesign" "open"]})

(def page-selected
  {:type :grid/page-selected :grid/id "my-tasks" :page 2})

(def page-size-selected
  {:type :grid/page-size-selected :grid/id "my-tasks" :page-size 50})

;; ---------------------------------------------------------------------------
;; The browser sends the query

;; It is time to send. One grid may do this shortly after the last change, and another
;; when the user clicks Apply.
(def send-now
  {:type :grid/send :grid/id "my-tasks"})

;; This goes to the server, with the whole query. Every event that answers it has the
;; same `:request-id`, so the browser can ignore answers to older requests.
(def query-submitted
  {:type       :grid/query-submitted
   :grid/id    "my-tasks"
   :request-id 7
   :query      example-queries/filtered-by-exclusion})

;; ---------------------------------------------------------------------------
;; The server checks the query

;; The view does not allow this query, so it does not reach the backend. The problems
;; come from `pavlov-web-data-grid.query/query-problems`.
(def query-rejected
  {:type       :grid/query-rejected
   :grid/id    "my-tasks"
   :request-id 7
   :problems   [{:problem :unknown-column :column :password}
                {:problem :not-allowed :column :title :ability :group}]})

;; The query is allowed. A backend needs nothing else to run it: the view says where
;; the rows come from, and the query says which ones the user wants.
(def run-query!
  {:type       :grid/run-query!
   :grid/id    "my-tasks"
   :request-id 7
   :view       example-views/tasks
   :query      example-queries/filtered-by-exclusion})

;; The browser has sent request 8, so nobody needs the answer to request 7. This only
;; saves the database some work, and a backend that cannot cancel may ignore it. The
;; answer may already be on its way, so the browser still checks each `:request-id`.
(def cancel-query!
  {:type :grid/cancel-query! :grid/id "my-tasks" :request-id 7})

;; ---------------------------------------------------------------------------
;; The backend answers

;; The rows are ready. This result has `:result/total-pending?`, so `total-counted` or
;; `total-failed` will follow. Without that key, this is the last answer.
(def query-succeeded
  {:type       :grid/query-succeeded
   :grid/id    "my-tasks"
   :request-id 7
   :result     example-results/filtered-by-exclusion})

;; There are no rows to show.
(def query-failed
  {:type       :grid/query-failed
   :grid/id    "my-tasks"
   :request-id 7
   :reason     :timeout})

;; The total arrived after the rows.
(def total-counted
  {:type       :grid/total-counted
   :grid/id    "my-tasks"
   :request-id 7
   :total      48210})

;; The rows are still good, so they stay on the screen without a total.
(def total-failed
  {:type       :grid/total-failed
   :grid/id    "my-tasks"
   :request-id 7
   :reason     :timeout})

;; ---------------------------------------------------------------------------
;; The server draws the answer

;; This goes to the browser, which runs the DOM ops. One request can cause two of
;; these: one for the rows, and one for a total that arrives later, like this one.
(def drawn
  {:type       :grid/drawn
   :grid/id    "my-tasks"
   :request-id 7
   :ops        [{:selector "#my-tasks .total"
                 :kind     :set
                 :member   "textContent"
                 :value    "48,210 tasks"}]})

;; Every example.
(def all
  [sort-toggled
   filter-set
   filter-cleared
   all-filters-cleared
   search-changed
   column-shown
   column-hidden
   column-moved
   grouping-set
   aggregates-set
   group-toggled
   page-selected
   page-size-selected
   send-now
   query-submitted
   query-rejected
   run-query!
   cancel-query!
   query-succeeded
   query-failed
   total-counted
   total-failed
   drawn])
