(ns pavlov-data-grid.features.open-groups
  "Groups that the user opens to see what is in them: the groups of the next level, or
  rows.

  An address says which group it is, such as `[5 2 0]`: the number of the page's query,
  and then a position for each level. The groups of a page, or of an open group, are a
  list, whose address is all but the last of theirs.

  - `group-lists` starts a bthread for the list of each page of groups
  - a list starts a bthread for each group in it that the user opens
  - that one shows the group, and starts one for the list in it, if it has groups
  - `group-closings` shows that a group is closed

  All but the first and the last end when what they are about has gone. So a late answer
  or a click on an old page finds nobody waiting."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:group-page-size {:optional true :default 50} [:int {:min 1}]]]})

(defn- groups?
  [{:keys [columns]}]
  (boolean (some :group? columns)))

(defn- client-events
  [config]
  (when (groups? config)
    (let [entries [[:group [:vector {:min 2 :max 20} [:int {:min 0}]]]]]
      {:data-grid/group-opened entries
       :data-grid/group-closed entries})))

(defn- until-gone
  "The events that end what is about the group or the list at an address: a new page, or
  the group or one around it closing or loading again."
  [grid-id address]
  (let [around (into #{} (map #(subvec address 0 %)) (range 2 (inc (count address))))
        this-or-around [:and {:grid/id grid-id} [:member? :group around]]]
    {:data-grid/query-requested {:grid/id grid-id :purpose :rows}
     :data-grid/group-opened this-or-around
     :data-grid/group-closed this-or-around}))

(defn- toggle-ops
  "Show a group as open or closed. The button then does the other."
  [grid-id address open?]
  (let [class (view/group-class "data-grid__group-toggle" address)]
    [(view/set-attribute grid-id class "aria-expanded" open?)
     (view/set-attribute grid-id class "pavlov-send"
                         (view/message {:type (if open?
                                                :data-grid/group-closed
                                                :data-grid/group-opened)
                                        :grid/id grid-id
                                        :group address}))
     (view/set-property grid-id (view/group-class "data-grid__group-rows" address)
                        "hidden" (not open?))]))

(defn- note-ops
  "Say something below the rows of a group, or nothing."
  [grid-id address text state]
  [(view/set-attribute grid-id (view/group-class "data-grid__group-rows" address)
                       "data-state" state)
   (view/set-property grid-id (view/group-class "data-grid__group-status" address)
                      "textContent" text)
   (view/set-property grid-id (view/group-class "data-grid__group-retry" address)
                      "hidden" (not= "failed" state))])

(defn- body-op
  [grid-id address html]
  (view/set-property grid-id (view/group-class "data-grid__group-body" address)
                     "innerHTML" html))

(defn- shown-text
  "What a group does not show. Its count is that of its rows, and the number of groups in
  it is unknown."
  [{:keys [rows group-by more?]} row-count]
  (cond
    (empty? rows) "No rows"
    (not more?) ""
    group-by (str "The first " (view/grouped-digits (count rows)) " groups")
    :else (str "The first " (view/grouped-digits (count rows))
               " of " (view/grouped-digits row-count) " rows")))

(def ^:private failure-text
  {:timeout "The database took too long"
   :error "Could not load this group"})

(declare make-list-bthread)

(defn- make-group-bthread
  "Load a group and show what is in it. `group` is its row in the list."
  [grid-id {:keys [rows->html] :as config} {:keys [address parts group attempt]}]
  (let [query {:grid/id grid-id :purpose :group :group address :request/id attempt}]
    (b/scenario
     [{:request #{(view/send-ops (concat (toggle-ops grid-id address true)
                                         [(body-op grid-id address "")]
                                         (note-ops grid-id address "Loading" "loading")))}}
      {:request #{(assoc query :type :data-grid/query-requested :parts parts)}}
      {:wait-where {:data-grid/rows-loaded query
                    :data-grid/query-failed query}}
      (fn [{{:keys [type rows group-by reason] :as answer} :event}]
        (if (= :data-grid/query-failed type)
          {:bid {:request #{(view/send-ops
                             (note-ops grid-id address (failure-text reason) "failed"))}}}
          (let [shown {:address address :rows rows :group-by group-by}]
            {:bid {:request #{(view/send-ops
                               (cons (body-op grid-id address (rows->html shown))
                                     (note-ops grid-id address
                                               (shown-text answer (:count group))
                                               "shown")))}}
             :state (when group-by (assoc shown :parts parts))})))
      (fn [{groups :state}]
        {:bid (when groups
                {:bthreads {[grid-id :group-list address attempt]
                            (make-list-bthread grid-id config groups)}})})]
     {:until-where (until-gone grid-id address)})))

(defn- parts-within
  "The parts for the query of a group: those of the list that it is in, with one column
  less to group by, and with its value as a condition."
  [parts config group-by {:keys [value]}]
  (-> parts
      (update :grouping (comp vec rest))
      (update-in [:group :path] (fnil conj []) [group-by value])
      (update :group assoc :number 1 :size (:group-page-size config))))

(defn- make-list-bthread
  "Open the groups of one list when the user asks for it. One that is open already loads
  again."
  [grid-id config {:keys [address rows group-by parts]}]
  (let [groups (into {} (map-indexed (fn [i group] [(conj address i) group])) rows)
        waiting {:wait-where {:data-grid/group-opened
                              [:and {:grid/id grid-id}
                               [:member? :group (set (keys groups))]]}}]
    (b/scenario
     [waiting
      (fn [{attempt :state {address :group} :event}]
        (let [group (get groups address)]
          {:bid (assoc waiting
                       :bthreads
                       {[grid-id :group address attempt]
                        (make-group-bthread
                         grid-id config
                         {:address address
                          :attempt attempt
                          :group group
                          :parts (parts-within parts config group-by group)})})
           :state (inc attempt)
           :next-step :current}))]
     {:initial-state 1
      :until-where (until-gone grid-id address)})))

(defn- make-lists-bthread
  "Start a bthread for the groups of each page that is shown, with the parts that it was
  loaded with."
  [grid-id config]
  (b/step
   (fn [parts event]
     (let [{:keys [address group-by]} event
           shown? (= :data-grid/page-shown (:type event))]
       [(if (= :data-grid/query-requested (:type event)) (:parts event) parts)
        (cond-> {:wait-where {:data-grid/query-requested {:grid/id grid-id
                                                          :purpose :rows}
                              :data-grid/page-shown {:grid/id grid-id}}}
          (and shown? group-by)
          (assoc :bthreads
                 {[grid-id :group-list address]
                  (make-list-bthread grid-id config (assoc event :parts parts))}))]))))

(defn- make-closings-bthread
  [grid-id]
  (b/scenario
   [{:wait-where {:data-grid/group-closed {:grid/id grid-id}}}
    (fn [{{address :group} :event}]
      {:bid {:request #{(view/send-ops
                         (concat (toggle-ops grid-id address false)
                                 [(body-op grid-id address "")]
                                 (note-ops grid-id address "" "closed")))}}
       :next-step :first})]))

(defn- make-bthreads
  [grid-id config]
  (when (groups? config)
    {:group-lists (make-lists-bthread grid-id config)
     :group-closings (make-closings-bthread grid-id)}))

(defn- group-heading
  "Make a group's label the button that opens it."
  [grid-id address label]
  [:button {:class "data-grid__group-toggle"
            :type "button"
            :data-group (view/address-text address)
            :aria-expanded "false"
            :pavlov-on-click view/message-type
            :pavlov-send (view/message {:type :data-grid/group-opened
                                        :grid/id grid-id
                                        :group address})}
   [:span {:class "data-grid__group-arrow" :aria-hidden "true"}]
   label])

(defn- group-rows
  "The place for what is in a group. The group's bthread fills it."
  [grid-id address]
  (let [group (view/address-text address)]
    [:div {:class "data-grid__group-rows"
           :data-group group
           :hidden true
           :role "presentation"
           ;; For the indent. The rows of a page are at level 0.
           :style (str "--dg-level: " (dec (count address)))}
     [:div {:class "data-grid__group-body" :data-group group :role "presentation"}]
     [:div {:class "data-grid__group-note" :role "row"}
      [:div {:role "gridcell"}
       [:span {:class "data-grid__group-status" :data-group group :role "status"}]
       [:button {:class "data-grid__button data-grid__group-retry"
                 :type "button"
                 :data-group group
                 :hidden true
                 :pavlov-on-click view/message-type
                 :pavlov-send (view/message {:type :data-grid/group-opened
                                             :grid/id grid-id
                                             :group address})}
        "Try again"]]]]))

(defn- limit-to-group
  "Leave only the rows that have the values of a group and of those around it."
  [query {:keys [path number size]} {:keys [dialect] :as config}]
  (reduce (fn [query [column-id value]]
            (let [expression (view/expression (view/find-column config column-id) dialect)]
              (view/add-condition query (if (nil? value)
                                          [:is expression nil]
                                          [:= expression value]))))
          (assoc query :limit size :offset (* (dec number) size))
          path))

(def feature
  {:id :open-groups
   :config config-entries
   :client-events client-events
   :bthreads make-bthreads
   :sql {:group limit-to-group}
   :group-heading group-heading
   :group-rows group-rows})
