(ns pavlov-data-grid.features.counting
  "How many rows there are, on all pages, or how many groups if the grid shows those.

  It is a query of its own, so that the rows do not wait for it. A source that is
  too large to count can have `:count :none`."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:count {:optional true :default :exact} [:enum :exact :none]]]})

(defn- text-op
  [grid-id text]
  (view/set-property grid-id "data-grid__total" "textContent" text))

(defn- row-count-op
  "Tell screen readers how many rows there are, with those of the headings. Groups and what
  is in them have no number that they could count to."
  [grid-id {:keys [header-row-count]} {:keys [total group-by]}]
  (view/set-attribute grid-id "data-grid__table" "aria-rowcount"
                      (if (and total (not group-by))
                        (+ header-row-count total)
                        -1)))

(defn- total-text
  [{:keys [total group-by]}]
  (if (nil? total)
    "Total unknown"
    (str (view/grouped-digits total)
         (if group-by " group" " row")
         (when (not= 1 total) "s"))))

(defn- make-count-bthread
  "Count the rows that `parts` give, and announce the total. It is nil if the
  query fails. The next count ends this one."
  [grid-id config request-id parts]
  (let [query {:grid/id grid-id :purpose :count}
        this-query (assoc query :request/id request-id)]
    (b/scenario
     [{:request #{(assoc this-query :type :data-grid/query-requested :parts parts)}}
      {:request #{(view/send-ops [(text-op grid-id "Counting")])}}
      {:wait-where {:data-grid/count-loaded this-query
                    :data-grid/query-failed this-query}}
      (fn [{answer :event}]
        {:bid {:request #{{:type :data-grid/total-changed
                           :grid/id grid-id
                           :total (:total answer)
                           :group-by (:group-by answer)}}}
         :state answer})
      (fn [{answer :state}]
        {:bid {:request #{(view/send-ops
                           [(text-op grid-id (total-text answer))
                            (row-count-op grid-id config answer)])}}})]
     {:until-where {:data-grid/query-requested
                    (assoc query :request/id (inc request-id))}})))

(defn- make-counting-bthread
  "Count the rows for the first query, and for the next query after each change
  in which rows match, or a restored view. The query has the parts to count with, so this needs to
  know nothing of other features."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [stale? request-id] :as state}
           (cond-> (or state {:stale? true :request-id 1})
             (or (view/affects? event #{:rows})
                 (contains? #{:data-grid/retry-requested :data-grid/view-restored}
                            (:type event)))
             (assoc :stale? true))
           waiting {:wait-where
                    {:data-grid/part-changed {:grid/id grid-id}
                     :data-grid/retry-requested {:grid/id grid-id}
                     :data-grid/view-restored {:grid/id grid-id}
                     :data-grid/query-requested {:grid/id grid-id
                                                 :purpose :rows}}}]
       (if (and stale? (= :data-grid/query-requested (:type event)))
         [{:stale? false :request-id (inc request-id)}
          (assoc waiting :bthreads
                 {[grid-id :count request-id]
                  (make-count-bthread grid-id config request-id (:parts event))})]
         [state waiting])))))

(defn- make-bthreads
  [grid-id config]
  (when (= :exact (:count config))
    {:counting (make-counting-bthread grid-id config)}))

(defn- controls
  [_grid-id _config]
  [:span {:class "data-grid__total"}])

(def feature
  {:id :counting
   :config config-entries
   :bthreads make-bthreads
   :controls controls})
