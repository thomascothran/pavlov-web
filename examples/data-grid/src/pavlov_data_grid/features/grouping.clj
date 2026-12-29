(ns pavlov-data-grid.features.grouping
  "The columns to group by, and the group that the grid is focused on.

  Two bthreads: `grouping` decides what they are, and `group-bar` shows them. A grouping is
  a vector of column IDs, from the outermost.

  A focus is the path to one group, as `[[column-id value]]`. The grid then shows only what
  is in that group, and the columns of the path are no longer to group by. They are
  remembered, for the way back.

  The part `:grouping` has the `:columns` that are still to group by, and the `:focus`. The
  query then gives the groups of the first column. A query for the rows within a group has
  the rest of them."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b])
  (:import (java.time DateTimeException LocalDate LocalDateTime OffsetDateTime)))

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
     ;; Dropped before another column, or as the last.
     :data-grid/grouping-placed [[:column (into [:enum] ids)]
                                 [:before {:optional true}
                                  [:maybe (into [:enum] ids)]]]
     :data-grid/grouping-removed [[:column (into [:enum] ids)]]
     ;; How much of the focus to keep. 0 is the whole grid.
     :data-grid/focus-left [[:depth [:int {:min 0 :max 10}]]]}))

(defn- allowed
  "Leave out what comes twice, and what is too deep."
  [config ids]
  (into [] (comp (distinct) (take (max-depth config))) ids))

(defn- place
  "The state with a column before another, or as the last. It may be new. The columns in
  focus stay as they are."
  [{:keys [grouping focus] :as state} config {:keys [column before]}]
  (let [[focused others] (split-at (count focus) grouping)
        [earlier later] (split-with #(not= before %) (remove #{column} others))
        placed (vec (concat focused earlier [column] later))]
    (if (or (= before column)
            (some #{column} focused)
            (< (max-depth config) (count placed)))
      state
      (assoc state :grouping placed))))

(defn- fitting
  "The part of a focus that the grouping has columns for."
  [focus grouping]
  (into []
        (comp (take-while (fn [[[column-id] grouped-id]] (= column-id grouped-id)))
              (map first))
        (map vector focus grouping)))

;; A focus in a link

(def ^:private max-text-length 200)

(defn- value->text
  "The text of a value for a link, from which `text->value` makes an equal one."
  [value]
  (cond
    ;; Its own text is shorter than what the database compares with.
    (instance? Float value) (str (double value))
    (instance? java.sql.Timestamp value) (str (.toLocalDateTime ^java.sql.Timestamp value))
    :else (str value)))

(defn- parse-number
  "A `Double` for what only that can be, such as 1.0E300, and exact otherwise."
  [text]
  (when (re-matches #"NaN|-?Infinity|-?[0-9.]+(E[+-]?[0-9]+)?" text)
    (if (re-find #"[NIE]" text)
      (parse-double text)
      (bigdec text))))

(defn- text->value
  "Return nil for a text that is not of the column's type."
  [{:keys [type]} text]
  (try
    (case type
      :integer (when (re-matches #"-?[0-9]+" text)
                 (or (parse-long text) (biginteger text)))
      :decimal (parse-number text)
      :boolean (parse-boolean text)
      :date (LocalDate/parse text)
      :timestamp (if (re-find #"(Z|[+-][0-9:]+)$" (subs text (min 11 (count text))))
                   (OffsetDateTime/parse text)
                   (LocalDateTime/parse text))
      text)
    (catch DateTimeException _ nil)
    (catch NumberFormatException _ nil)))

(defn- focus-params
  [focus]
  (for [[column-id value] focus
        :let [param-name (str "focus." (name column-id))]]
    (if (nil? value)
      [(str param-name ".empty") ""]
      [param-name (value->text value)])))

(defn- restored-value
  "The value that a link has for a column, in a vector, or nil if it has none that is
  right."
  [{:keys [id] :as column} event]
  (let [param-name (str "focus." (name id))
        [text] (view/param-values event param-name)]
    (cond
      (seq (view/param-values event (str param-name ".empty"))) [nil]
      (and text (<= (count text) max-text-length))
      (when-some [value (text->value column text)]
        [value]))))

(defn- restore
  "The grouping and focus of a restored view. Leave out what the config does not allow."
  [config event]
  (let [ids (into {} (map (juxt (comp name :id) :id)) (group-columns config))
        grouping (allowed config (keep ids (view/param-values event "group")))]
    {:grouping grouping
     :focus (into []
                  (comp (map #(when-let [[value] (restored-value
                                                  (view/find-column config %) event)]
                                [% value]))
                        (take-while some?))
                  grouping)}))

(defn- params
  "What a link has. It leaves out a focus on a very long text, which might not fit."
  [{:keys [grouping focus]}]
  (let [focus-params (focus-params focus)]
    (into (mapv #(vector "group" (name %)) grouping)
          (when (every? #(<= (count (peek %)) max-text-length) focus-params)
            focus-params))))

(defn- change
  "The state after an event."
  [{:keys [grouping focus] :as state} config event]
  (case (:type event)
    :data-grid/grouping-added
    (assoc state :grouping (allowed config (conj grouping (:column event))))

    :data-grid/grouping-placed
    (place state config event)

    :data-grid/grouping-removed
    (let [grouping (filterv #(not= (:column event) %) grouping)]
      (assoc state :grouping grouping :focus (fitting focus grouping)))

    :data-grid/focus-requested
    (assoc state :focus (fitting (into focus (:path event)) grouping))

    :data-grid/focus-left
    (assoc state :focus (into [] (take (:depth event)) focus))

    :data-grid/view-restored
    (assoc (restore config event) :announced nil)

    ;; Our own announcement.
    :data-grid/part-changed
    (assoc state :announced (:value event))

    state))

(defn- make-grouping-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [grouping focus announced] :as state}
           (change (or state {:grouping [] :focus [] :announced nil}) config event)
           value {:columns (subvec grouping (count focus)) :focus focus}]
       [state
        (cond-> {:wait-where {:data-grid/grouping-added {:grid/id grid-id}
                              :data-grid/grouping-placed {:grid/id grid-id}
                              :data-grid/grouping-removed {:grid/id grid-id}
                              :data-grid/focus-requested {:grid/id grid-id}
                              :data-grid/focus-left {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}}
          (not= value announced)
          (assoc :request #{(view/part-changed grid-id :grouping value
                                               (if announced #{:rows} #{})
                                               (params state))}))]))))

(defn- chip-class
  [place]
  (str "data-grid__group-chip[data-place=\"" place "\"]"))

(defn- crumb-class
  "A step of the way to the group in focus, or a class in it."
  ([place]
   (str "data-grid__crumb[data-place=\"" place "\"]"))
  ([place class]
   (str (crumb-class place) " ." class)))

(defn- room?
  "True if the user can group by another column."
  [config {:keys [columns focus]}]
  (< (+ (count columns) (count focus)) (max-depth config)))

(defn- accepted
  "The columns that can be dropped on the bar: new ones if there is room, and those that
  are there, to change the order."
  [config {:keys [columns focus] :as value}]
  (if (room? config value)
    (remove (into #{} (map first) focus) (map :id (group-columns config)))
    columns))

(defn- chip-ops
  "Show the columns to group by in the bar, which has a chip for each place."
  [grid-id config {:keys [columns focus] :as value}]
  (concat
   (for [place (range (max-depth config))
         :let [{:keys [id label]} (view/find-column config (get columns place))
               class (chip-class place)]
         op (cons (view/set-property grid-id class "hidden" (nil? id))
                  (when id
                    [(view/set-property grid-id class "textContent" label)
                     (view/set-attribute grid-id class "aria-label"
                                         (str "Do not group by " label))
                     (view/set-attribute grid-id class "pavlov-drag" (name id))
                     (view/set-attribute grid-id class "pavlov-drag-label" label)
                     (view/set-attribute grid-id class "pavlov-send"
                                         (view/message
                                          {:type :data-grid/grouping-removed
                                           :grid/id grid-id
                                           :column id}))]))]
     op)
   (let [used (into (set columns) (map first) focus)]
     (for [{:keys [id]} (group-columns config)]
       (view/set-property grid-id (view/column-class "data-grid__group-choice" id)
                          "hidden" (contains? used id))))
   [(view/set-property grid-id "data-grid__add-group" "hidden"
                       (not (room? config value)))
    (view/set-attribute grid-id "data-grid__group-bar" "pavlov-accepts"
                        (view/accepts (accepted config value)))]))

(defn- crumb-ops
  "Show the way to the group in focus. Its last step is where the grid is."
  [grid-id {:keys [group-label] :as config} {:keys [focus]}]
  (cons
   (view/set-property grid-id "data-grid__crumbs" "hidden" (empty? focus))
   (for [place (range (inc (max-depth config)))
         :let [[column-id value] (get focus (dec place))
               set-text (fn [class text]
                          (view/set-property grid-id (crumb-class place class)
                                             "textContent" text))]
         op (cond-> [(view/set-property grid-id (crumb-class place) "hidden"
                                        (< (count focus) place))
                     (view/set-attribute grid-id (crumb-class place) "aria-current"
                                         (= place (count focus)))]
              column-id
              (conj (set-text "data-grid__group-column"
                              (:label (view/find-column config column-id)))
                    (set-text "data-grid__group-value" (group-label column-id value))))]
     op)))

(defn- focus-class
  "Where the keyboard goes on after a click, because what was clicked can be gone.
  `clicked` is `:crumbs` if it was about the focus."
  [config {:keys [columns focus] :as value} clicked]
  (cond
    (and (= :crumbs clicked) (seq focus)) (crumb-class (count focus))
    (= :crumbs clicked) (chip-class 0)
    (room? config value) "data-grid__add-group"
    :else (chip-class (dec (count columns)))))

(defn- make-bar-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [value drawn connected? clicked] :as state}
           (cond-> (or state {:value nil :drawn nil :connected? false :clicked nil})
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (contains? #{:data-grid/grouping-added :data-grid/grouping-removed}
                        (:type event))
             (assoc :clicked :bar)

             (contains? #{:data-grid/focus-requested :data-grid/focus-left} (:type event))
             (assoc :clicked :crumbs)

             (= :data-grid/view-restored (:type event))
             (assoc :clicked nil)

             (= :data-grid/part-changed (:type event))
             (assoc :value (:value event))

             ;; Our own request, so the browser has the grouping as it is now.
             (= :pavlov.web.server/send-event (:type event))
             (as-> state (assoc state :drawn (:value state) :clicked nil)))]
       [state
        (cond-> {:wait-on #{:pavlov.web.server/connected}
                 :wait-where {:data-grid/part-changed {:grid/id grid-id :part :grouping}
                              :data-grid/grouping-added {:grid/id grid-id}
                              :data-grid/grouping-removed {:grid/id grid-id}
                              :data-grid/focus-requested {:grid/id grid-id}
                              :data-grid/focus-left {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}}
          (and connected? value (not= value drawn))
          (assoc :request
                 #{(view/send-ops
                    (concat (chip-ops grid-id config value)
                            (crumb-ops grid-id config value)
                            (when clicked
                              [{:selector (view/selector
                                           grid-id (focus-class config value clicked))
                                :kind :call
                                :member "focus"
                                :args []}])))}))]))))

(defn- make-bthreads
  [grid-id config]
  (when (seq (group-columns config))
    {:grouping (make-grouping-bthread grid-id config)
     :group-bar (make-bar-bthread grid-id config)}))

(defn- bar
  "`chip-ops` fills in the chips. The menu closes itself when something in it is chosen,
  because its buttons are for that too."
  [grid-id config]
  (let [menu-id (str "data-grid-" (name grid-id) "-group-menu")
        anchor (str "--" menu-id)]
    [:div (merge {:class "data-grid__group-bar" :role "group" :aria-label "Group by"}
                 (view/drop-attributes {:type :data-grid/grouping-placed
                                        :grid/id grid-id}))
     [:span {:class "data-grid__group-bar-label" :aria-hidden "true"} "Group by"]
     (for [place (range (max-depth config))]
       [:button {:class "data-grid__button data-grid__group-chip"
                 :type "button"
                 :data-place place
                 :hidden true
                 :title "Do not group by this. Drag it to change the order"
                 :pavlov-on-click view/message-type}])
     [:button {:class "data-grid__button data-grid__add-group"
               :type "button"
               :aria-label "Add a column to group by"
               :popovertarget menu-id
               :style (str "anchor-name: " anchor)}
      "+ Column"]
     [:span {:class "data-grid__group-hint" :aria-hidden "true"} "or drag a heading here"]
     [:div {:class "data-grid__menu data-grid__group-menu"
            :id menu-id
            :popover "auto"
            :role "group"
            :aria-label "Columns to group by"
            :style (str "position-anchor: " anchor)}
      (for [{:keys [id label]} (group-columns config)]
        [:button {:class "data-grid__menu-item data-grid__group-choice"
                  :type "button"
                  :data-column (name id)
                  :popovertarget menu-id
                  :popovertargetaction "hide"
                  :pavlov-on-click view/message-type
                  :pavlov-send (view/message {:type :data-grid/grouping-added
                                              :grid/id grid-id
                                              :column id})}
         label])]]))

(defn- crumbs
  "The way back from the group in focus. `crumb-ops` fills it in."
  [grid-id config]
  [:nav {:class "data-grid__crumbs" :aria-label "Group in focus" :hidden true}
   (for [place (range (inc (max-depth config)))]
     [:button {:class "data-grid__crumb"
               :type "button"
               :data-place place
               :pavlov-on-click view/message-type
               :pavlov-send (view/message {:type :data-grid/focus-left
                                           :grid/id grid-id
                                           :depth place})}
      (if (zero? place)
        "All groups"
        (list [:span {:class "data-grid__group-column"}]
              " "
              [:span {:class "data-grid__group-value"}]))])])

(defn- toolbar
  [grid-id config]
  (when (seq (group-columns config))
    (list (bar grid-id config)
          (crumbs grid-id config))))

(defn- heading-attributes
  [{:keys [group?] :as column}]
  (when group?
    (view/drag-attributes column)))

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
  "Turn a query for rows into one for the groups of a column. A group has a `:value`, a
  `:count`, and an aggregate for each `[column-id aggregate]`."
  [query column-id {:keys [columns dialect] :as config}]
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
                             aggregates)))))

(defn- apply-grouping
  [query {[column-id] :columns focus :focus} config]
  (cond-> (view/having-values query focus config)
    column-id (group-rows column-id config)))

(defn- apply-focus
  "Rows that leave the grid are never groups, but are those of the group in focus."
  [query {:keys [focus]} config]
  (view/having-values query focus config))

(def feature
  {:id :grouping
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :sql {:grouping apply-grouping}
   :all-rows-sql {:grouping apply-focus}
   :toolbar toolbar
   :heading-attributes heading-attributes})
