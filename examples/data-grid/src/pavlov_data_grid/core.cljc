(ns pavlov-data-grid.core
  "The bthreads that every grid has, whatever its features. Each one waits only
  for its own grid's events, because a page's grids share one bprogram."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def client-events
  "The events a browser may send to the core."
  (constantly {:data-grid/retry-requested []}))

(defn- make-query-bthread
  "Gather the parts that features announce, and ask for the rows when the browser
  connects, when a part changes and when a view is restored. It does not know what
  any part means.

  Its priority is below that of the features. One click can change several parts,
  and this must wait for all of them. See PLAN.md."
  [grid-id]
  (b/step
   (fn [state event]
     (let [state (or state {:parts {} :request-id 1 :needed? false
                             :connected? false})
           state (case (:type event)
                   :pavlov.web.server/connected
                   (assoc state :connected? true :needed? true)

                   (:data-grid/retry-requested :data-grid/view-restored)
                   (assoc state :needed? true)

                   :data-grid/part-changed
                   (cond-> (assoc-in state [:parts (:part event)] (:value event))
                     (seq (:affects event)) (assoc :needed? true))

                   :data-grid/query-requested
                   (-> state
                       (assoc :needed? false)
                       (update :request-id inc))

                   state)]
       [state
        (cond-> {:wait-on #{:pavlov.web.server/connected}
                 :wait-where {:data-grid/part-changed {:grid/id grid-id}
                              :data-grid/retry-requested {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}
                 :priority -10}
          (and (:connected? state) (:needed? state))
          (assoc :request #{{:type :data-grid/query-requested
                             :grid/id grid-id
                             :purpose :rows
                             :request/id (:request-id state)
                             :parts (:parts state)}}))]))))

(defn- make-page-bthread
  "Show the answer to one query. The next query ends it, so an answer that comes
  late finds nobody waiting."
  [grid-id request-id parts rows->html]
  (let [query {:grid/id grid-id :purpose :rows}
        this-query (assoc query :request/id request-id)]
    (b/scenario
     [{:wait-where {:data-grid/rows-loaded this-query
                    :data-grid/query-failed this-query}}
      (fn [{{:keys [type rows group-by more? reason]} :event}]
        (if (= :data-grid/query-failed type)
          {:bid {:request #{{:type :data-grid/page-failed
                             :grid/id grid-id
                             :reason reason}}}}
          {:bid {:request #{(view/send-ops
                             [(view/set-property grid-id "data-grid__body"
                                                 "innerHTML"
                                                 (rows->html {:address [request-id]
                                                              :parts parts
                                                              :rows rows
                                                              :group-by group-by}))
                              (view/set-property grid-id "data-grid__table"
                                                 "scrollTop" 0)])}}
           :state {:type :data-grid/page-shown
                   :grid/id grid-id
                   :address [request-id]
                   :rows rows
                   :group-by group-by
                   :more? more?}}))
      (fn [{page-shown :state}]
        {:bid (when page-shown
                {:request #{page-shown}})})]
     {:until-where {:data-grid/query-requested
                    (assoc query :request/id (inc request-id))}})))

(defn- make-rows-bthread
  "Start a bthread for each query for rows."
  [grid-id rows->html]
  (let [waiting {:wait-where {:data-grid/query-requested {:grid/id grid-id
                                                          :purpose :rows}}}]
    (b/scenario
     [waiting
      (fn [{{request-id :request/id parts :parts} :event}]
        {:bid (assoc waiting
                     :bthreads {[grid-id :page request-id]
                                (make-page-bthread grid-id request-id parts rows->html)})
         :next-step :current})])))

(def ^:private failure-text
  {:timeout "The database took too long"
   :error "Could not load the rows"})

(defn- status
  "What to tell the user after `event`. The state is for CSS."
  [{:keys [type rows reason]} empty-text]
  (case type
    :data-grid/query-requested {:state "loading" :text "Loading"}
    :data-grid/page-shown (if (empty? rows)
                            {:state "empty" :text empty-text}
                            {:state "shown" :text ""})
    :data-grid/page-failed {:state "failed" :text (failure-text reason)}))

(defn- make-notices-bthread
  "Say whether the grid is loading, is empty, or has failed.

  The host app may know better than \"No rows\" why the grid is empty. A bthread of its own
  then requests this event, with nil to go back, and the grid says so from its next answer:

  ```clojure
  {:type :data-grid/empty-text-set :grid/id :order-lines :text \"Select an order\"}
  ```

  Browsers cannot send it."
  [grid-id]
  (let [waiting {:wait-where {:data-grid/query-requested {:grid/id grid-id :purpose :rows}
                              :data-grid/page-shown {:grid/id grid-id}
                              :data-grid/page-failed {:grid/id grid-id}
                              :data-grid/empty-text-set {:grid/id grid-id}}}]
    (b/scenario
     [waiting
      (fn [{:keys [event] empty-text :state}]
        (if (= :data-grid/empty-text-set (:type event))
          {:bid waiting
           :state (:text event)
           :next-step :current}
          (let [{:keys [state text]} (status event (or empty-text "No rows"))]
            {:bid {:request #{(view/send-ops
                               [(view/set-property grid-id "data-grid__status"
                                                   "textContent" text)
                                (view/set-property grid-id "data-grid__retry"
                                                   "hidden" (not= "failed" state))
                                (view/set-attribute grid-id "data-grid__frame"
                                                    "data-state" state)
                                ;; The old rows stay behind the message, but nothing
                                ;; answers their controls any more.
                                (view/set-property grid-id "data-grid__body"
                                                   "inert" (= "failed" state))
                                (view/set-attribute grid-id "data-grid__table"
                                                    "aria-busy" (= "loading" state))])}}
             :next-step :first})))])))

(defn make-bthreads
  "Return `{name bthread}` for one grid. `rows->html` draws the rows. It takes a map
  with the `:rows`, their `:address`, which is a vector with the number of the query, and
  `:group-by`, the column whose groups they are, if they are groups. The page itself has the
  `:parts` of its query. A feature that draws another page than the first can add its
  `:offset`."
  [grid-id rows->html]
  {:query (make-query-bthread grid-id)
   :rows (make-rows-bthread grid-id rows->html)
   :notices (make-notices-bthread grid-id)})
