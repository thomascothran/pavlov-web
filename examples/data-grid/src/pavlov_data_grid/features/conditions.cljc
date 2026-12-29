(ns pavlov-data-grid.features.conditions
  "Conditions that the host app sets, for example to show only the lines of the
  order that is selected in another grid.

  A bthread of the host requests an event such as this:

  ```clojure
  {:type :data-grid/condition-set
   :grid/id :order-lines
   :id :order                      ; to replace the condition later
   :value [:= :order_id 42]}
  ```

  `:value` is a HoneySQL condition with the database's names, `nil` for no
  condition, or `:none` to show no rows at all. Browsers cannot send this event,
  and a link does not have the conditions."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-conditions-bthread
  [grid-id]
  (b/step
   (fn [state event]
     (let [{:keys [conditions announced] :as state}
           (cond-> (or state {:conditions {} :announced {}})
             (= :data-grid/condition-set (:type event))
             (update :conditions
                     (fn [conditions]
                       (if (some? (:value event))
                         (assoc conditions (:id event) (:value event))
                         (dissoc conditions (:id event)))))

             ;; Our own announcement.
             (= :data-grid/part-changed (:type event))
             (assoc :announced (:value event)))]
       [state
        (cond-> {:wait-where {:data-grid/condition-set {:grid/id grid-id}}}
          (not= conditions announced)
          (assoc :request #{(view/part-changed grid-id :conditions conditions
                                               #{:rows})}))]))))

(defn- make-bthreads
  [grid-id _config]
  {:conditions (make-conditions-bthread grid-id)})

(defn- add-conditions
  [query conditions _config]
  (reduce view/add-condition
          query
          (for [condition (vals conditions)]
            (if (= :none condition)
              [:= [:inline 1] [:inline 0]]
              condition))))

(def feature
  {:id :conditions
   :bthreads make-bthreads
   :sql {:conditions add-conditions}})
