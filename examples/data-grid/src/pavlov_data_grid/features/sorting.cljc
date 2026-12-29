(ns pavlov-data-grid.features.sorting
  "The order of the rows.

  Two bthreads: `sort` decides the order, and `sort-marks` shows it in the
  headings. An order is a vector of `[column-id direction]`, the first of which
  counts most."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:sort {:optional true :default []}
           [:vector [:tuple :keyword [:enum :asc :desc]]]]]
   :column [[:sort? {:optional true} :boolean]]})

(defn- sortable-ids
  [{:keys [columns]}]
  (into [] (comp (filter :sort?) (map :id)) columns))

(defn- check
  [{:keys [sort] :as config}]
  (let [ids (map first sort)]
    (or (when-let [[id] (seq (remove (set (sortable-ids config)) ids))]
          (str ":sort names " id ", which is not a column with :sort? true"))
        (when-not (or (empty? ids) (apply distinct? ids))
          ":sort names a column twice"))))

(defn- client-events
  [config]
  (when-let [ids (seq (sortable-ids config))]
    {:data-grid/sort-clicked
     [[:column (into [:enum] ids)]
      [:shift? {:optional true} :boolean]]}))

(def ^:private next-direction
  {nil :asc
   :asc :desc
   :desc nil})

(defn- after-click
  "The order after a click on a heading. The column goes from no order to
  ascending, descending, and back to none. With Shift, the others stay."
  [order {:keys [column shift?]}]
  (let [direction (next-direction (get (into {} order) column))
        others (if shift? order (filterv #(= column (first %)) order))]
    (cond
      (nil? direction) (filterv #(not= column (first %)) others)
      (some #(= column (first %)) others) (mapv #(if (= column (first %))
                                                   [column direction]
                                                   %)
                                                others)
      :else (conj others [column direction]))))

(defn- params
  "What a link has for an order, which is nothing for the config's own."
  [config order]
  (cond
    (= order (:sort config)) []
    (empty? order) [["sort" "none"]]
    :else (mapv (fn [[column direction]]
                  ["sort" (str (name column) "." (name direction))])
                order)))

(defn- restore
  "The order in a restored view. Leave out what the config does not allow."
  [config event]
  (let [texts (view/param-values event "sort")
        allowed (into {}
                      (for [id (sortable-ids config)
                            direction [:asc :desc]]
                        [(str (name id) "." (name direction)) [id direction]]))
        order (reduce (fn [order [column :as item]]
                        (if (some #(= column (first %)) order)
                          order
                          (conj order item)))
                      []
                      (keep allowed texts))]
    (if (or (seq order) (= ["none"] texts))
      order
      (:sort config))))

(defn- make-sort-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [order announced] :as state}
           (cond-> (or state {:order (:sort config) :announced nil})
             (= :data-grid/sort-clicked (:type event))
             (update :order after-click event)

             (= :data-grid/view-restored (:type event))
             (assoc :order (restore config event) :announced nil)

             ;; Our own announcement.
             (= :data-grid/part-changed (:type event))
             (assoc :announced (:value event)))]
       [state
        (cond-> {:wait-where {:data-grid/sort-clicked {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}}
          (not= order announced)
          (assoc :request #{(view/part-changed grid-id :sort order
                                               (if announced #{:order} #{})
                                               (params config order))}))]))))

(defn- mark-ops
  "Show each column's direction and, if there are several, its place."
  [grid-id column-ids order]
  (let [directions (into {} order)
        places (zipmap (map first order) (rest (range)))]
    (mapcat (fn [id]
              [(view/set-attribute grid-id (view/column-class "data-grid__heading" id)
                                   "aria-sort"
                                   ({:asc "ascending" :desc "descending"}
                                    (directions id)
                                    "none"))
               (view/set-property grid-id
                                  (str (view/column-class "data-grid__heading" id)
                                       " .data-grid__sort-place")
                                  "textContent"
                                  (if (and (places id) (< 1 (count order)))
                                    (str (places id))
                                    ""))])
            column-ids)))

(defn- make-marks-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [order drawn connected?] :as state}
           (cond-> (or state {:order nil :drawn nil :connected? false})
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (= :data-grid/part-changed (:type event))
             (assoc :order (:value event))

             ;; Our own request, so the browser has the order as it is now.
             (= :pavlov.web.server/send-event (:type event))
             (as-> state (assoc state :drawn (:order state))))]
       [state
        (cond-> {:wait-on #{:pavlov.web.server/connected}
                 :wait-where {:data-grid/part-changed {:grid/id grid-id
                                                       :part :sort}}}
          (and connected? order (not= order drawn))
          (assoc :request #{(view/send-ops
                             (mark-ops grid-id (sortable-ids config) order))}))]))))

(defn- make-bthreads
  [grid-id config]
  (when (seq (sortable-ids config))
    {:sort (make-sort-bthread grid-id config)
     :sort-marks (make-marks-bthread grid-id config)}))

(defn- heading
  "Make the label of a column that can be sorted a button."
  [grid-id {:keys [id sort?]} label]
  (if sort?
    [:button {:class "data-grid__sort"
              :type "button"
              :title "Sort. With Shift, sort by several columns"
              :pavlov-on-click view/message-type
              :pavlov-send (view/message {:type :data-grid/sort-clicked
                                          :grid/id grid-id
                                          :column id})}
     [:span {:class "data-grid__sort-label"} label]
     [:span {:class "data-grid__sort-arrow" :aria-hidden "true"}]
     [:span {:class "data-grid__sort-place"}]]
    label))

(defn- add-order
  "Sort by the columns of `order`, and then by the row key, which was there
  before."
  [query order {:keys [dialect] :as config}]
  (let [items (for [[id direction] order]
                ((:order-by dialect) (view/column-name (view/find-column config id))
                                     direction))
        names (set (map first items))]
    (cond-> query
      (seq items)
      (update :order-by #(into (vec items) (remove (comp names first)) %)))))

(def feature
  {:id :sorting
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :sql {:sort add-order}
   :heading heading})
