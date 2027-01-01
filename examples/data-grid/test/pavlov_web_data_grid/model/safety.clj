(ns pavlov-web-data-grid.model.safety
  "What must never happen, in any order of events."
  (:require [pavlov-web-data-grid.schema :as schema]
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
   ::events-match-their-schemas      (make-events-match-their-schemas)})
