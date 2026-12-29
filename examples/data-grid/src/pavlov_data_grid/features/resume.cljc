(ns pavlov-data-grid.features.resume
  "Bring back a view after a lost connection or from a link.

  A view is a vector of `[name text]`, which this passes on without knowing what
  any of it means. Two bthreads: `restore` starts the grid with the view that the
  browser has, and `confirm` tells the browser of each new view."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn- client-events
  "A grid waits for this event, so one with a strange view must not be dropped.
  Each feature checks what is in it."
  [_config]
  {:data-grid/resume-requested [[:params {:optional true} :any]]})

(defn- pairs
  "What `params`, which can be anything, has of the right shape."
  [params]
  (if (sequential? params)
    (filterv #(and (vector? %) (= 2 (count %)) (every? string? %)) params)
    []))

(defn- make-restore-bthread
  "Hold back the grid's queries until its features have the browser's view. There
  is then one query for that view, and none for the default one."
  [grid-id]
  (b/step
   (fn [restored? event]
     (let [restored? (or restored? (= :data-grid/view-restored (:type event)))]
       [restored?
        (cond-> {:wait-where {:data-grid/resume-requested {:grid/id grid-id}}}
          (not restored?)
          (assoc :block-where {:data-grid/query-requested {:grid/id grid-id}})

          (= :data-grid/resume-requested (:type event))
          (assoc :request #{{:type :data-grid/view-restored
                             :grid/id grid-id
                             :params (pairs (:params event))}}))]))))

(defn- in-order
  "Sort a view by name, and leave texts with the same name in their order."
  [params]
  (vec (sort-by first params)))

(defn- make-confirm-bthread
  "Send the view when it is not the one that the browser has. Like the query, this
  waits until every feature has reacted."
  [grid-id]
  (b/step
   (fn [state event]
     (let [{:keys [parts known restored?] :as state}
           (cond-> (or state {:parts {} :known nil :restored? false})
             (:params event)
             (as-> state (if (= :data-grid/view-restored (:type event))
                           (assoc state :restored? true :known (in-order (:params event)))
                           (assoc-in state [:parts (:part event)] (:params event))))

             ;; Our own request.
             (= :pavlov.web.server/send-event (:type event))
             (assoc :known (get-in event [:event :params])))
           params (in-order (mapcat val parts))]
       [state
        (cond-> {:wait-where {:data-grid/part-changed {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}
                 :priority -10}
          (and restored? (not= params known))
          (assoc :request #{{:type :pavlov.web.server/send-event
                             :event {:type :data-grid.client/view-confirmed
                                     :grid/id grid-id
                                     :params params}}}))]))))

(defn- make-bthreads
  [grid-id _config]
  {:restore (make-restore-bthread grid-id)
   :confirm (make-confirm-bthread grid-id)})

(def feature
  {:id :resume
   :client-events client-events
   :bthreads make-bthreads})
