(ns pavlov-web-data-grid.model.safety
  "What must never happen, in any order of events."
  (:require [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.schema :as schema]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-old-answer-is-not-applied-first
  "Request 1 is answered after request 2 was submitted, and before its answer."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::old-answer-applied-first :invariant-violated true}}}]
   {:until-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}))

(defn- make-old-answer-is-not-applied-last
  "Request 1 is answered after request 2, and would replace the newer rows."
  []
  (b/scenario
   [{:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::old-answer-applied-last :invariant-violated true}}}]))

(defn- make-query-with-problems-is-not-run
  []
  (b/scenario
   [{:wait-where {:grid/run-query! {:grid/id "asks-for-password"}}}
    {:request #{{:type ::query-with-problems-was-run :invariant-violated true}}}]))

(defn- make-result-is-drawn-once
  "Two grids can both be on request 1, and each must draw only its own result."
  []
  (b/scenario
   [{:wait-where {:grid/drawn {:grid/id "all-projects" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "all-projects" :request-id 1}}}
    {:request #{{:type ::result-drawn-twice :invariant-violated true}}}]))

(defn- make-nothing-is-submitted-until-send
  "From now until the user sends, no query may be submitted."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks"}}}
    {:request #{{:type ::submitted-without-send :invariant-violated true}}}]
   {:until-where {:grid/send {:grid/id "my-tasks"}}}))

(defn- make-nothing-is-submitted-again-until-send
  "The same, after each query that is submitted."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks"}}}
    (fn [{:keys [event]}]
      {:bid       {:wait-where {:grid/query-submitted {:grid/id "my-tasks"}}
                   :bthreads   {[::nothing-is-submitted-until-send (:request-id event)]
                                (make-nothing-is-submitted-until-send)}}
       :next-step :current})]))

(defn- make-column-is-sorted-once
  "However the user clicks, no column is in the sort twice."
  []
  (b/scenario
   [{:wait-on #{:grid/query-submitted}}
    (fn [{:keys [event]}]
      (let [columns (map :column (get-in event [:query :query/sort]))]
        {:bid       (cond-> {:wait-on #{:grid/query-submitted}}
                      (not= columns (distinct columns))
                      (assoc :request #{{:type               ::column-sorted-twice
                                         :invariant-violated true}}))
         :next-step :current}))]))

(defn- make-changes-stay-in-their-grid
  "The user only ever changes the tasks grid, so the projects grid keeps its first query."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted
                  [:and
                   {:grid/id "all-projects"}
                   [:not [:at [:query] [:= example-queries/another-view]]]]}}
    {:request #{{:type ::another-grid-was-changed :invariant-violated true}}}]))

(def ^:private changes-the-list
  "What changes which tasks are listed, or their order."
  #{:grid/sort-toggled :grid/filter-set :grid/filter-cleared :grid/all-filters-cleared})

(defn- make-changing-the-list-goes-back-to-page-1
  "Page 3 of the old list means nothing in the new one. So after such a change, page 1 is
  the only page to submit, until the user selects another."
  []
  (b/scenario
   [(fn [{:keys [event state]}]
      (let [{:keys [type query]} event
            changed?             (cond
                                   (changes-the-list type)      true
                                   (= :grid/page-selected type) false
                                   :else                        (:changed? state))]
        {:bid       (cond-> {:wait-where (zipmap (conj changes-the-list
                                                       :grid/page-selected
                                                       :grid/query-submitted)
                                                 (repeat {:grid/id "my-tasks"}))}
                      (and changed? query (not= 1 (:query/page query)))
                      (assoc :request #{{:type               ::old-page-of-a-new-list
                                         :invariant-violated true}}))
         :state     {:changed? changed?}
         :next-step :current}))]
   {:initial-state {:changed? false}}))

(def ^:private valid-event?
  (update-vals schema/events schema/make-validator))

(defn- make-events-match-their-schemas
  []
  (b/scenario
   [{:wait-on (set (keys valid-event?))}
    (fn [{:keys [event]}]
      {:bid       (cond-> {:wait-on (set (keys valid-event?))}
                    (not ((valid-event? (:type event)) event))
                    (assoc :request #{{:type               ::event-does-not-match-schema
                                       :event              event
                                       :invariant-violated true}}))
       :next-step :current})]))

(defn make-bthreads
  []
  {::old-answer-is-not-applied-first (make-old-answer-is-not-applied-first)
   ::old-answer-is-not-applied-last  (make-old-answer-is-not-applied-last)
   ::query-with-problems-is-not-run  (make-query-with-problems-is-not-run)
   ::result-is-drawn-once            (make-result-is-drawn-once)
   ::column-is-sorted-once           (make-column-is-sorted-once)
   ::changes-stay-in-their-grid      (make-changes-stay-in-their-grid)

   ::changing-the-list-goes-back-to-page-1 (make-changing-the-list-goes-back-to-page-1)

   ::nothing-is-submitted-until-send       (make-nothing-is-submitted-until-send)
   ::nothing-is-submitted-again-until-send (make-nothing-is-submitted-again-until-send)

   ::events-match-their-schemas      (make-events-match-their-schemas)})
