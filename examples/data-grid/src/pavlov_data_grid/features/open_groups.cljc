(ns pavlov-data-grid.features.open-groups
  "Groups that the user opens to see what is in them: a page of the groups of the next
  level, or of rows.

  An address says which group on the screen it is, such as `[5 2 0]`: the number of the
  page's query, and then a position for each level. The groups of a page, or of an open
  group, are a list, whose address is all but the last of theirs. A path says which group
  it is in the data, as `[[column-id value]]`, whatever page it is on.

  - `group-lists` starts bthreads for the list of each page of groups
  - a list starts a bthread for each group in it that the user opens, or that was open
    before the rows changed. Another tells of the group that the user wants to focus on
  - the one of a group shows a page of it, and starts those for the list there, if it has
    groups. Another page of the group is another bthread
  - `group-limit` closes the oldest group when there are too many
  - `group-closings` shows that a group is closed

  A group announces `:data-grid/group-shown` with its rows, like the core's `page-shown`.

  All but the first and the last two end when what they are about has gone. So a late
  answer or a click on an old page finds nobody waiting."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:group-page-size {:optional true :default 50} [:int {:min 1}]]
          [:max-open-groups {:optional true :default 10} [:int {:min 1}]]]})

(defn- groups?
  [{:keys [columns]}]
  (boolean (some :group? columns)))

(defn- check
  "A group and those around it are all open, and must fit."
  [{:keys [columns max-group-depth max-open-groups] :as config}]
  (when (groups? config)
    (let [depth (min max-group-depth (count (filter :group? columns)))]
      (when (< max-open-groups depth)
        (str ":max-open-groups is " max-open-groups ", but " depth
             " groups can be open inside each other")))))

(defn- client-events
  [config]
  (when (groups? config)
    (let [group [:group [:vector {:min 2 :max 20} [:int {:min 0}]]]]
      ;; Opening a group that is open shows another page of it, or loads it again. The
      ;; limit only keeps the sums that follow within a long.
      {:data-grid/group-opened [group
                                [:page {:optional true} [:int {:min 1 :max 1000000000}]]]
       :data-grid/group-closed [group]
       :data-grid/group-focused [group]})))

;; Which groups are open

(defn- inside?
  "True if a path or an address is that of a group, or of one inside it."
  [path outer]
  (= outer (take (count outer) path)))

(defn- close
  [open path]
  (into [] (remove #(inside? (:path %) path)) open))

(defn- path-at
  [open address]
  (some #(when (= address (:address %)) (:path %)) open))

(defn- keep-shown
  "Leave out the groups that are in a list but not on its new page. `path` is that of the
  group around the list."
  [open path {:keys [group-by rows]}]
  (let [shown (into #{} (map (fn [{:keys [value]}] [group-by value])) rows)]
    (filterv (fn [group]
               (or (not (inside? (:path group) path))
                   (= path (:path group))
                   (contains? shown (get (:path group) (count path)))))
             open)))

(defn- track
  "The open groups after an event, as `{:path :address}`, and the one opened last at the
  end. A group stays when the rows change, until the new page turns out not to have it. Its
  address is an old one until it has loaded again."
  [open {:keys [type purpose parts group] :as event}]
  (case type
    :data-grid/query-requested
    (let [path (get-in parts [:group :path])
          loading {:path path :address group}]
      (cond
        (not= :group purpose) open
        (some #(= path (:path %)) open) (mapv #(if (= path (:path %)) loading %) open)
        :else (conj open loading)))

    ;; Its bthread asks for the rows, and that adds a group that was not open. What was
    ;; open inside it is closed.
    :data-grid/group-opened
    (if-let [path (path-at open group)]
      (conj (close open path) {:path path :address group})
      open)

    :data-grid/group-closed
    (if-let [path (path-at open group)]
      (close open path)
      open)

    :data-grid/page-shown
    (keep-shown open [] event)

    :data-grid/rows-loaded
    (if-let [path (path-at open group)]
      (keep-shown open path event)
      open)

    open))

(defn- waiting-for-changes
  "Bid for the events that `track` needs."
  [grid-id]
  {:wait-where {:data-grid/query-requested {:grid/id grid-id}
                :data-grid/group-opened {:grid/id grid-id}
                :data-grid/group-closed {:grid/id grid-id}
                :data-grid/rows-loaded {:grid/id grid-id :purpose :group}
                :data-grid/page-shown {:grid/id grid-id}}})

(defn- closed-first
  "The open group to close when there are too many: the oldest that has no open group in
  it, and is not the last one opened. There is one, because `check` leaves room for that
  one and those around it."
  [open]
  (let [around-another? (fn [{:keys [path]}]
                          (some #(and (not= path (:path %)) (inside? (:path %) path))
                                open))]
    (first (remove around-another? (pop open)))))

(defn- make-limit-bthread
  [grid-id {:keys [max-open-groups]}]
  (b/step
   (fn [open event]
     (let [open (track (or open []) event)]
       [open
        (cond-> (waiting-for-changes grid-id)
          (< max-open-groups (count open))
          (assoc :request #{{:type :data-grid/group-closed
                             :grid/id grid-id
                             :group (:address (closed-first open))}}))]))))

;; Drawing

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

(defn- last-page
  "The number of the last page, or nil if the total is unknown."
  [{:keys [size total]}]
  (when total
    (max 1 (quot (+ total size -1) size))))

(defn- next-page?
  [{:keys [number more?] :as pager}]
  (if-let [last-page (last-page pager)]
    (< number last-page)
    more?))

(defn- several-pages?
  [{:keys [number] :as pager}]
  (or (< 1 number) (next-page? pager)))

(defn- range-text
  "Which rows, or groups, a page has. `shown` is their number, if it is known."
  [{:keys [number size total shown]}]
  (let [before (* (dec number) size)
        to (if shown (+ before shown) (min total (* number size)))
        text (str (view/grouped-digits (inc before)) "–" (view/grouped-digits to))]
    (if total
      (str text " of " (view/grouped-digits total) " rows")
      (str "Groups " text))))

(def ^:private failure-text
  {:timeout "The database took too long"
   :error "Could not load this group"})

(defn- note
  "What to say below a group's rows. The range is there at once if the total is known, so
  that the buttons answer before the rows do."
  [{:keys [total shown] :as pager} state reason]
  (case state
    "loading" (if (and total (several-pages? pager)) (range-text pager) "Loading")
    "failed" (failure-text reason)
    "shown" (cond
              (zero? shown) "No rows"
              (several-pages? pager) (range-text pager)
              :else "")))

(defn- note-ops
  "Show what is below the rows of a group. `pager` has the `:number` and `:size` of the
  page, the `:total` if it is known, and else whether there are `:more?`. When the page is
  there, it has the number of rows `:shown`."
  [grid-id address {:keys [number] :as pager} state reason]
  (let [last-page (last-page pager)
        in-group #(view/group-class % address)
        to-page (fn [number]
                  {:type :data-grid/group-opened
                   :grid/id grid-id :group address :page number})
        button-ops (fn [class number]
                     (view/button-ops grid-id (in-group class)
                                      (when number (to-page number))))]
    (concat
     [(view/set-attribute grid-id (in-group "data-grid__group-rows") "data-state" state)
      (view/set-property grid-id (in-group "data-grid__group-status")
                         "textContent" (note pager state reason))
      (view/set-property grid-id (in-group "data-grid__group-pager")
                         "hidden" (not (several-pages? pager)))
      (view/set-property grid-id (in-group "data-grid__group-retry")
                         "hidden" (not= "failed" state))
      (view/set-attribute grid-id (in-group "data-grid__group-retry")
                          "pavlov-send" (view/message (to-page number)))]
     (button-ops "data-grid__group-first" (when (< 1 number) 1))
     (button-ops "data-grid__group-previous" (when (< 1 number) (dec number)))
     (button-ops "data-grid__group-next" (when (next-page? pager) (inc number)))
     (button-ops "data-grid__group-last"
                 (when (and last-page (< number last-page)) last-page)))))

(defn- body-op
  [grid-id address html]
  (view/set-property grid-id (view/group-class "data-grid__group-body" address)
                     "innerHTML" html))

;; Lists and groups

(declare make-list-bthreads)

(defn- make-group-bthread
  "Load a page of a group and show it. `group` is its row in the list, and `reopen` has the
  paths to open in it."
  [grid-id {:keys [rows->html] :as config} {:keys [address parts group attempt reopen]}]
  (let [query {:grid/id grid-id :purpose :group :group address :request/id attempt}
        {:keys [number size]} (:group parts)
        ;; Its count is that of its rows. How many groups are in it is unknown.
        pager (cond-> {:number number :size size}
                (empty? (get-in parts [:grouping :columns])) (assoc :total (:count group)))]
    (b/scenario
     ;; What it shows stays until the new page is there.
     [{:request #{(view/send-ops (concat (toggle-ops grid-id address true)
                                         (note-ops grid-id address pager "loading" nil)))}}
      {:request #{(assoc query :type :data-grid/query-requested :parts parts)}}
      {:wait-where {:data-grid/rows-loaded query
                    :data-grid/query-failed query}}
      (fn [{{:keys [type rows group-by more? reason]} :event}]
        (if (= :data-grid/query-failed type)
          {:bid {:request #{(view/send-ops
                             (cons (body-op grid-id address "")
                                   (note-ops grid-id address pager "failed" reason)))}}
           :state {:address address :rows []}}
          (let [page {:address address
                      :rows rows
                      :group-by group-by
                      ;; The groups of each page have addresses of their own.
                      :offset (* (dec number) size)}
                pager (assoc pager :shown (count rows) :more? more?)]
            {:bid {:request #{(view/send-ops
                               (cons (body-op grid-id address (rows->html page))
                                     (note-ops grid-id address pager "shown" nil)))}}
             :state page})))
      (fn [{{:keys [group-by] :as page} :state}]
        {:bid (cond-> {:request #{(assoc page :type :data-grid/group-shown
                                         :grid/id grid-id)}}
                group-by (assoc :bthreads
                                (make-list-bthreads grid-id config
                                                    (assoc page :parts parts :reopen reopen)
                                                    attempt)))})]
     {:until-where (until-gone grid-id address)})))

(defn- parts-within
  "The parts for the query of a group: those of the list that it is in, with one column
  less to group by, and with its value as a condition."
  [parts {:keys [group-page-size]} path page {row-count :count}]
  (let [parts (update-in parts [:grouping :columns] (comp vec rest))
        size group-page-size
        last-page (when (empty? (get-in parts [:grouping :columns]))
                    (last-page {:size size :total row-count}))]
    (assoc parts :group {:path path
                         :number (cond-> (or page 1) last-page (min last-page))
                         :size size})))

(defn- make-list-bthread
  "Open the groups of one list when the user asks for it, and at once those of `reopen`.
  `groups` has them by address, each with its `:path`."
  [grid-id config {:keys [address groups parts reopen]}]
  (let [waiting {:wait-where {:data-grid/group-opened
                              [:and {:grid/id grid-id}
                               [:member? :group (set (keys groups))]]}}
        opened (fn [address attempt page reopen]
                 (let [{:keys [path group]} (get groups address)]
                   {[grid-id :group address attempt]
                    (make-group-bthread
                     grid-id config
                     {:address address
                      :attempt attempt
                      :group group
                      :parts (parts-within parts config path page group)
                      :reopen (filterv #(inside? % path) reopen)})}))]
    (b/scenario
     [(assoc waiting :bthreads
             (into {}
                   (for [[address {:keys [path]}] groups
                         :when (some #{path} reopen)]
                     (opened address 0 1 reopen))))
      (fn [{attempt :state {:keys [group page]} :event}]
        {:bid (assoc waiting :bthreads (opened group attempt page []))
         :state (inc attempt)
         :next-step :current})]
     {:initial-state 1
      :until-where (until-gone grid-id address)})))

(defn- make-focus-bthread
  "Tell of the group in one list that the user wants to focus on, by its path."
  [grid-id {:keys [address groups]}]
  (b/scenario
   [{:wait-where {:data-grid/group-focused
                  [:and {:grid/id grid-id}
                   [:member? :group (set (keys groups))]]}}
    (fn [{{:keys [group]} :event}]
      {:bid {:request #{{:type :data-grid/focus-requested
                         :grid/id grid-id
                         :path (get-in groups [group :path])}}}
       :next-step :first})]
   {:until-where (until-gone grid-id address)}))

(defn- make-list-bthreads
  "The bthreads for the groups on a page, or on a page of a group. `attempt` tells those of
  one address apart."
  [grid-id config {:keys [address rows group-by offset parts] :as page} attempt]
  (let [outer-path (get-in parts [:group :path] [])
        groups (into {}
                     (map-indexed (fn [i {:keys [value] :as group}]
                                    [(conj address (+ (or offset 0) i))
                                     {:path (conj outer-path [group-by value])
                                      :group group}]))
                     rows)
        page (assoc page :groups groups)]
    {[grid-id :group-list address attempt] (make-list-bthread grid-id config page)
     [grid-id :group-focus address attempt] (make-focus-bthread grid-id page)}))

(defn- make-lists-bthread
  "Start the bthreads for the groups of each page that is shown, with the parts that it was
  loaded with."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [parts open] :as state}
           (cond-> (update (or state {:parts nil :open []}) :open track event)
             (= [:data-grid/query-requested :rows] ((juxt :type :purpose) event))
             (assoc :parts (:parts event)))]
       [state
        (cond-> (waiting-for-changes grid-id)
          (and (= :data-grid/page-shown (:type event)) (:group-by event))
          (assoc :bthreads
                 (make-list-bthreads grid-id config
                                     (assoc event :parts parts :reopen (map :path open))
                                     0)))]))))

(defn- make-closings-bthread
  [grid-id]
  (b/scenario
   [{:wait-where {:data-grid/group-closed {:grid/id grid-id}}}
    (fn [{{address :group} :event}]
      {:bid {:request #{(view/send-ops
                         (concat (toggle-ops grid-id address false)
                                 [(body-op grid-id address "")
                                  (view/set-attribute
                                   grid-id
                                   (view/group-class "data-grid__group-rows" address)
                                   "data-state" "closed")]))}}
       :next-step :first})]))

(defn- make-bthreads
  [grid-id config]
  (when (groups? config)
    {:group-lists (make-lists-bthread grid-id config)
     :group-limit (make-limit-bthread grid-id config)
     :group-closings (make-closings-bthread grid-id)}))

(defn- group-heading
  "Make a group's label the button that opens it, with one beside it to focus on it."
  [grid-id address label]
  (let [group (view/address-text address)]
    (list
     [:button {:class "data-grid__group-toggle"
               :type "button"
               :data-group group
               :aria-expanded "false"
               :pavlov-enter ""
               :pavlov-on-click view/message-type
               :pavlov-send (view/message {:type :data-grid/group-opened
                                           :grid/id grid-id
                                           :group address})}
      [:span {:class "data-grid__group-arrow" :aria-hidden "true"}]
      label]
     [:button {:class "data-grid__group-focus"
               :type "button"
               :data-group group
               :title "Show only this group"
               :aria-label "Show only this group"
               :pavlov-on-click view/message-type
               :pavlov-send (view/message {:type :data-grid/group-focused
                                           :grid/id grid-id
                                           :group address})}
      "Focus"])))

(defn- pager
  "`note-ops` fills it in. The buttons are before the range, whose length changes, so that
  they stay where they are."
  [group]
  [:span {:class "data-grid__group-pager" :data-group group :role "group"
          :aria-label "Pages of this group" :hidden true}
   (for [[class label text shortcut] [["data-grid__group-first" "First page" "«"]
                                      ["data-grid__group-previous" "Previous page" "‹" "PageUp"]
                                      ["data-grid__group-next" "Next page" "›" "PageDown"]
                                      ["data-grid__group-last" "Last page" "»"]]]
     [:button {:class ["data-grid__button" class]
               :type "button"
               :data-group group
               :aria-disabled "true"
               :aria-keyshortcuts shortcut
               :aria-label label}
      text])])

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
      [:div {:class "data-grid__group-controls" :role "gridcell" :tabindex -1}
       (pager group)
       [:span {:class "data-grid__group-status" :data-group group :role "status"}]
       [:button {:class "data-grid__button data-grid__group-retry"
                 :type "button"
                 :data-group group
                 :hidden true
                 :pavlov-on-click view/message-type}
        "Try again"]]]]))

(defn- limit-to-group
  "Leave only a page of the rows, or groups, that are in a group."
  [query {:keys [path number size]} config]
  (assoc (view/having-values query path config)
         :limit size
         :offset (* (dec number) size)))

(def feature
  {:id :open-groups
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :sql {:group limit-to-group}
   :group-heading group-heading
   :group-rows group-rows})
