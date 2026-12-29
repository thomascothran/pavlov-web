(ns pavlov-data-grid.features.grouping
  "The columns to group by.

  Two bthreads: `grouping` decides which columns they are, and `group-bar` shows them. A
  grouping is a vector of column IDs, from the outermost.

  The part `:grouping` has the columns that are still to group by. The query then gives
  the groups of the first. A query for the rows within a group has the rest of them."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:max-group-depth {:optional true :default 3} [:int {:min 1 :max 10}]]]
   :column [[:group? {:optional true} :boolean]
            [:aggregates {:optional true}
             [:vector {:min 1} [:enum :sum :avg :min :max]]]]})

(def ^:private aggregates-of-type
  {:integer #{:sum :avg :min :max}
   :decimal #{:sum :avg :min :max}
   :date #{:min :max}
   :timestamp #{:min :max}})

(defn- check
  [{:keys [columns]}]
  (some (fn [{:keys [id type aggregates]}]
          (when-let [wrong (first (remove (get aggregates-of-type type #{}) aggregates))]
            (str id " is of the type " type ", which cannot have the aggregate " wrong)))
        columns))

(defn- group-columns
  [{:keys [columns]}]
  (filterv :group? columns))

(defn- max-depth
  [{:keys [max-group-depth] :as config}]
  (min max-group-depth (count (group-columns config))))

(defn- client-events
  [config]
  (when-let [ids (seq (map :id (group-columns config)))]
    {:data-grid/grouping-added [[:column (into [:enum] ids)]]
     :data-grid/grouping-removed [[:column (into [:enum] ids)]]}))

(defn- allowed
  "Leave out what comes twice, and what is too deep."
  [config ids]
  (into [] (comp (distinct) (take (max-depth config))) ids))

(defn- restore
  "The grouping of a restored view. Leave out what the config does not allow."
  [config event]
  (let [ids (into {} (map (juxt (comp name :id) :id)) (group-columns config))]
    (allowed config (keep ids (view/param-values event "group")))))

(defn- make-grouping-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [grouping announced] :as state}
           (cond-> (or state {:grouping [] :announced nil})
             (= :data-grid/grouping-added (:type event))
             (update :grouping #(allowed config (conj % (:column event))))

             (= :data-grid/grouping-removed (:type event))
             (update :grouping (partial filterv #(not= (:column event) %)))

             (= :data-grid/view-restored (:type event))
             (assoc :grouping (restore config event) :announced nil)

             ;; Our own announcement.
             (= :data-grid/part-changed (:type event))
             (assoc :announced (:value event)))]
       [state
        (cond-> {:wait-where {:data-grid/grouping-added {:grid/id grid-id}
                              :data-grid/grouping-removed {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}}
          (not= grouping announced)
          (assoc :request #{(view/part-changed grid-id :grouping grouping
                                               (if announced #{:rows} #{})
                                               (mapv #(vector "group" (name %))
                                                     grouping))}))]))))

(defn- chip-class
  [place]
  (str "data-grid__group-chip[data-place=\"" place "\"]"))

(defn- bar-ops
  "Show the grouping in the bar, which has a chip for each place."
  [grid-id config {:keys [grouping move-focus?]}]
  (let [full? (= (count grouping) (max-depth config))]
    (concat
     (for [place (range (max-depth config))
           :let [{:keys [id label]} (view/find-column config (get grouping place))
                 class (chip-class place)]
           op (cons (view/set-property grid-id class "hidden" (nil? id))
                    (when id
                      [(view/set-property grid-id class "textContent" label)
                       (view/set-attribute grid-id class "aria-label"
                                           (str "Do not group by " label))
                       (view/set-attribute grid-id class "pavlov-send"
                                           (view/message
                                            {:type :data-grid/grouping-removed
                                             :grid/id grid-id
                                             :column id}))]))]
       op)
     (for [{:keys [id]} (group-columns config)]
       (view/set-property grid-id (view/column-class "data-grid__group-choice" id)
                          "hidden" (boolean (some #{id} grouping))))
     [(view/set-property grid-id "data-grid__add-group" "hidden" full?)]
     ;; What the user pressed can be gone.
     (when move-focus?
       [{:selector (view/selector grid-id (if full?
                                            (chip-class (dec (count grouping)))
                                            "data-grid__add-group"))
         :kind :call
         :member "focus"
         :args []}]))))

(defn- make-bar-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [grouping drawn connected?] :as state}
           (cond-> (or state {:grouping nil :drawn nil :connected? false
                              :move-focus? false})
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (contains? #{:data-grid/grouping-added :data-grid/grouping-removed}
                        (:type event))
             (assoc :move-focus? true)

             (= :data-grid/view-restored (:type event))
             (assoc :move-focus? false)

             (= :data-grid/part-changed (:type event))
             (assoc :grouping (:value event))

             ;; Our own request, so the browser has the grouping as it is now.
             (= :pavlov.web.server/send-event (:type event))
             (as-> state (assoc state :drawn (:grouping state) :move-focus? false)))]
       [state
        (cond-> {:wait-on #{:pavlov.web.server/connected}
                 :wait-where {:data-grid/part-changed {:grid/id grid-id :part :grouping}
                              :data-grid/grouping-added {:grid/id grid-id}
                              :data-grid/grouping-removed {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}}
          (and connected? grouping (not= grouping drawn))
          (assoc :request #{(view/send-ops (bar-ops grid-id config state))}))]))))

(defn- make-bthreads
  [grid-id config]
  (when (seq (group-columns config))
    {:grouping (make-grouping-bthread grid-id config)
     :group-bar (make-bar-bthread grid-id config)}))

(defn- toolbar
  "The group bar. `bar-ops` fills in the chips. The menu closes itself when something in
  it is chosen, because its buttons are for that too."
  [grid-id config]
  (when-let [columns (seq (group-columns config))]
    (let [menu-id (str "data-grid-" (name grid-id) "-group-menu")
          anchor (str "--" menu-id)]
      [:div {:class "data-grid__group-bar" :role "group" :aria-label "Group by"}
       [:span {:class "data-grid__group-bar-label" :aria-hidden "true"} "Group by"]
       (for [place (range (max-depth config))]
         [:button {:class "data-grid__button data-grid__group-chip"
                   :type "button"
                   :data-place place
                   :hidden true
                   :title "Do not group by this"
                   :pavlov-on-click view/message-type}])
       [:button {:class "data-grid__button data-grid__add-group"
                 :type "button"
                 :aria-label "Add a column to group by"
                 :popovertarget menu-id
                 :style (str "anchor-name: " anchor)}
        "+ Column"]
       [:div {:class "data-grid__menu data-grid__group-menu"
              :id menu-id
              :popover "auto"
              :role "group"
              :aria-label "Columns to group by"
              :style (str "position-anchor: " anchor)}
        (for [{:keys [id label]} columns]
          [:button {:class "data-grid__group-choice"
                    :type "button"
                    :data-column (name id)
                    :popovertarget menu-id
                    :popovertargetaction "hide"
                    :pavlov-on-click view/message-type
                    :pavlov-send (view/message {:type :data-grid/grouping-added
                                                :grid/id grid-id
                                                :column id})}
           label])]])))

(defn- group-order
  "The order of the groups, from that of the rows. An item is a HoneySQL expression, with
  a direction if a user can choose it. The others are the row key, which says nothing
  about groups."
  [order-by group-column {:keys [dialect columns]}]
  (let [expression (view/expression group-column dialect)
        aggregates (into {}
                         (for [{[aggregate] :aggregates :as column} columns
                               :when aggregate]
                           [(view/column-name column)
                            [aggregate (view/column-name column)]]))
        items (for [[item direction] order-by
                    :when direction
                    :let [item (if (= (view/column-name group-column) item)
                                 expression
                                 (aggregates item))]
                    :when item]
                [item direction])]
    (cond-> (vec items)
      (not-any? #(= expression (first %)) items)
      (conj ((:order-by dialect) expression :asc)))))

(defn- group-rows
  "Turn a query for rows into one for the groups of the first column of `grouping`. A
  group has a `:value`, a `:count`, and an aggregate for each `[column-id aggregate]`."
  [query [column-id] {:keys [columns dialect] :as config}]
  (if (nil? column-id)
    query
    (let [column (view/find-column config column-id)
          expression (view/expression column dialect)
          aggregates (for [{:keys [id aggregates] :as column} columns
                           aggregate (distinct aggregates)]
                       [[id aggregate] [aggregate (view/column-name column)]])]
      (-> query
          (update :order-by group-order column config)
          (assoc :result {:group-by column-id
                          :keys (into [:value :count] (map first) aggregates)}
                 :group-by [expression]
                 ;; The names only need to differ from each other.
                 :select (into [[expression :data_grid_value]
                                [[:count :*] :data_grid_count]]
                               (map-indexed (fn [i [_ aggregate]]
                                              [aggregate (keyword (str "data_grid_" i))]))
                               aggregates))))))

(def feature
  {:id :grouping
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :sql {:grouping group-rows}
   :toolbar toolbar})
