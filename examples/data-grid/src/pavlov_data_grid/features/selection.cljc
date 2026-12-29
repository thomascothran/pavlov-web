(ns pavlov-data-grid.features.selection
  "Rows that the user selects, on any page and in any open group. They stay selected when
  the rows change.

  Two bthreads: `selection` decides which rows, and `selection-marks` shows it. A browser
  names a row by its address: that of its page or group, and then its position. The server
  has the keys, so those of any type work, and a browser can select only what it was shown."
  (:require [clojure.string :as str]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:selection {:optional true}
           [:map {:closed true}
            [:max {:optional true :default 1000} [:int {:min 1 :max 10000}]]]]]})

(defn- check
  [{:keys [selection row-key]}]
  (when (and selection (empty? row-key))
    ":selection needs a :row-key, which says which row is which"))

(defn- client-events
  [{:keys [selection]}]
  (when selection
    {:data-grid/row-toggled [[:row [:vector {:min 2 :max 20} [:int {:min 0}]]]
                             ;; From the row toggled last to this one.
                             [:shift? {:optional true} :boolean]]
     ;; All rows that are in view, or none of them.
     :data-grid/page-selection-toggled []
     :data-grid/selection-cleared []}))

(defn- reads
  "The row key, which need not be a column of the grid."
  [{:keys [selection row-key]}]
  (when selection
    (for [column-name row-key]
      [[:row-key column-name] column-name])))

;; The rows on the screen, as a sorted map from address to key

(defn- without
  [shown address]
  (into (sorted-map)
        (remove (fn [[row _]] (= address (take (count address) row))))
        shown))

(defn- keys-by-address
  [{:keys [row-key]} {:keys [address offset rows group-by]}]
  (when-not group-by
    (map-indexed (fn [i row]
                   [(conj address (+ (or offset 0) i))
                    (into {} (map (juxt identity #(get row [:row-key %]))) row-key)])
                 rows)))

(defn- track
  "What is on the screen after an event."
  [shown config event]
  (case (:type event)
    :data-grid/page-shown (into (sorted-map) (keys-by-address config event))
    :data-grid/group-shown (into (without shown (:address event))
                                 (keys-by-address config event))
    :data-grid/group-closed (without shown (:group event))
    (or shown (sorted-map))))

(defn- waiting
  "Bid for what both bthreads follow."
  [grid-id]
  {:wait-where {:data-grid/page-shown {:grid/id grid-id}
                :data-grid/group-shown {:grid/id grid-id}
                :data-grid/group-closed {:grid/id grid-id}
                :data-grid/row-toggled {:grid/id grid-id}
                :data-grid/page-selection-toggled {:grid/id grid-id}
                :data-grid/selection-cleared {:grid/id grid-id}}})

;; Which rows are selected

(defn- choose
  "Select some rows, or no longer. If that is too many, change nothing and say so."
  [{:keys [selected] :as state} {{limit :max} :selection} row-keys on?]
  (let [selected (if on?
                   (into selected (comp (remove (set selected)) (distinct)) row-keys)
                   (into [] (remove (set row-keys)) selected))]
    (if (< limit (count selected))
      (assoc state :next {:type :data-grid/selection-refused :max limit})
      (assoc state
             :selected selected
             :next {:type :data-grid/selection-changed :row-keys selected}))))

(defn- between
  "The keys of the rows from one address to another, in either direction."
  [shown a b]
  (let [[start end] (sort [a b])]
    (vals (subseq shown >= start <= end))))

(defn- toggle-row
  [{:keys [shown selected anchor] :as state} config {:keys [row shift?]}]
  (let [selected? (set selected)
        anchor-key (get shown anchor)]
    (if-let [row-key (get shown row)]
      (-> (if (and shift? anchor-key)
            ;; They become what the row at the other end is.
            (choose state config (between shown anchor row) (selected? anchor-key))
            (choose state config [row-key] (not (selected? row-key))))
          (assoc :anchor row))
      state)))

(defn- change
  [{:keys [shown selected] :as state} config event]
  (case (:type event)
    :data-grid/row-toggled
    (toggle-row state config event)

    :data-grid/page-selection-toggled
    (cond-> state
      (seq shown) (choose config (vals shown)
                          (not (every? (set selected) (vals shown)))))

    :data-grid/selection-cleared
    (assoc state :anchor nil
           :selected []
           :next {:type :data-grid/selection-changed :row-keys []})

    ;; Our own announcements.
    (:data-grid/selection-changed :data-grid/selection-refused)
    (assoc state :next nil)

    (update state :shown track config event)))

(defn- make-selection-bthread
  "Announce `:data-grid/selection-changed` with the keys of all selected rows, in the order
  in which they were selected, as `:row-keys`. A key is a map from the database's names to
  its values."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [next] :as state}
           (change (or state {:shown (sorted-map) :selected [] :anchor nil :next nil})
                   config event)]
       [state
        (cond-> (waiting grid-id)
          next (assoc :request #{(assoc next :grid/id grid-id)}))]))))

;; Drawing

(defn- rows-selector
  "Match some rows, or a class in them."
  [grid-id addresses & [class]]
  (str/join ", "
            (for [address addresses]
              (cond-> (view/selector grid-id (str "data-grid__row[data-row=\""
                                                  (view/address-text address) "\"]"))
                class (str " ." class)))))

(defn- row-ops
  [grid-id addresses selected?]
  (when (seq addresses)
    [{:selector (rows-selector grid-id addresses)
      :kind :call :member "setAttribute" :args ["aria-selected" (str selected?)]}
     {:selector (rows-selector grid-id addresses "data-grid__select-row")
      :kind :set :member "checked" :value selected?}]))

(defn- look
  "What the browser should show: which rows on the screen are selected, whether that is
  `:all` or `:some` of them, how many are selected anywhere, and what to say."
  [{:keys [shown selected refused]}]
  (let [here (into #{} (comp (filter (comp selected val)) (map key)) shown)]
    {:rows here
     :page (cond
             (empty? here) :none
             (= (count here) (count shown)) :all
             :else :some)
     :count (count selected)
     :refused refused}))

(defn- page-ops
  [grid-id page]
  [(view/set-property grid-id "data-grid__select-page" "checked" (= :all page))
   (view/set-property grid-id "data-grid__select-page" "indeterminate" (= :some page))])

(defn- bar-ops
  [grid-id {row-count :count refused :refused}]
  [(view/set-property grid-id "data-grid__selection-count" "textContent"
                      (str (view/grouped-digits row-count) " selected"
                           (when refused
                             (str ". No more than " (view/grouped-digits refused)))))
   (view/set-property grid-id "data-grid__selection" "hidden"
                      (and (zero? row-count) (nil? refused)))])

(defn- mark-ops
  "The difference between what the browser shows and what it should."
  [grid-id drawn wanted]
  (let [bar #(select-keys % [:count :refused])]
    (concat
     (row-ops grid-id (sort (remove (:rows drawn) (:rows wanted))) true)
     (row-ops grid-id (sort (remove (:rows wanted) (:rows drawn))) false)
     (when (not= (:page drawn) (:page wanted)) (page-ops grid-id (:page wanted)))
     (when (not= (bar drawn) (bar wanted)) (bar-ops grid-id wanted)))))

(defn- redraw
  "Follow what the browser shows by itself: rows are drawn without a mark, and a checkbox
  changes when the user clicks it, also if the server then refuses."
  [{:keys [drawn shown] :as state} event]
  (case (:type event)
    :data-grid/page-shown (assoc-in state [:drawn :rows] #{})
    (:data-grid/group-shown :data-grid/group-closed)
    (let [others (without shown (or (:address event) (:group event)))]
      (assoc-in state [:drawn :rows]
                (into #{} (filter #(contains? others %)) (:rows drawn))))
    :data-grid/row-toggled
    (cond-> state
      ;; It has neither the one nor the other for certain.
      (contains? shown (:row event)) (update :unsure (fnil conj #{}) (:row event)))
    :data-grid/page-selection-toggled (assoc-in state [:drawn :page] nil)
    state))

(defn- make-marks-bthread
  "Its priority is below that of `selection`, so that a click is drawn once, as it ends."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [state (or state {:shown (sorted-map) :selected #{} :refused nil :unsure #{}
                            :connected? false :clear? false
                            :drawn {:rows #{} :page nil :count nil :refused nil}})
           {:keys [drawn unsure connected? clear?] :as state}
           (-> (redraw state event)
               (update :shown track config event)
               (as-> state
                     (case (:type event)
                       :pavlov.web.server/connected (assoc state :connected? true)
                       :data-grid/selection-changed (assoc state
                                                           :selected (set (:row-keys event))
                                                           :refused nil)
                       :data-grid/selection-refused (assoc state :refused (:max event))
                       :data-grid/selection-cleared (assoc state :clear? true)
                       ;; Our own request, so the browser has it as it is now.
                       :pavlov.web.server/send-event (assoc state :drawn (look state)
                                                            :unsure #{} :clear? false)
                       state)))
           {:keys [rows] :as wanted} (look state)
           [on off] ((juxt filter remove) rows unsure)
           ops (concat (mark-ops grid-id
                                 (update drawn :rows #(into #{} (remove unsure) %))
                                 (update wanted :rows #(into #{} (remove unsure) %)))
                       (row-ops grid-id (sort on) true)
                       (row-ops grid-id (sort off) false)
                       ;; Its button goes away, and the keyboard has to be somewhere.
                       (when clear?
                         [{:selector (view/selector grid-id "data-grid__select-page")
                           :kind :call :member "focus"
                           :args [{"preventScroll" true}]}]))]
       [state
        (cond-> (-> (waiting grid-id)
                    (assoc :wait-on #{:pavlov.web.server/connected} :priority -1)
                    (assoc-in [:wait-where :data-grid/selection-changed] {:grid/id grid-id})
                    (assoc-in [:wait-where :data-grid/selection-refused] {:grid/id grid-id}))
          (and connected? (seq ops))
          (assoc :request #{(view/send-ops ops)}))]))))

(defn- make-bthreads
  [grid-id {:keys [selection] :as config}]
  (when selection
    {:selection (make-selection-bthread grid-id config)
     :selection-marks (make-marks-bthread grid-id config)}))

;; Markup

(defn- lead-column
  "A column of checkboxes, before those of the grid."
  [{:keys [selection]}]
  (when selection
    {:width "2.75rem"
     :heading (fn [grid-id]
                [:input {:class "data-grid__checkbox data-grid__select-page"
                         :type "checkbox"
                         :autocomplete "off"
                         :aria-label "Select all rows in view"
                         :title "Select all rows in view"
                         :pavlov-on-click view/message-type
                         :pavlov-send (view/message
                                       {:type :data-grid/page-selection-toggled
                                        :grid/id grid-id})}])
     :row-attributes (fn [address]
                       {:data-row (view/address-text address)
                        :aria-selected "false"})
     :cell (fn [grid-id address]
             [:input {:class "data-grid__checkbox data-grid__select-row"
                      :type "checkbox"
                      :autocomplete "off"
                      :aria-label "Select this row"
                      :aria-keyshortcuts "Space"
                      :pavlov-on-click view/message-type
                      :pavlov-send (view/message {:type :data-grid/row-toggled
                                                  :grid/id grid-id
                                                  :row address})}])}))

(defn- selection-bar
  "What to do with the selected rows. `controls` are those of other features."
  [grid-id {:keys [selection]} controls]
  (when selection
    [:div {:class "data-grid__selection" :role "group" :aria-label "Selected rows"
           :hidden true}
     [:span {:class "data-grid__selection-count" :role "status"}]
     controls
     [:button {:class "data-grid__button"
               :type "button"
               :pavlov-on-click view/message-type
               :pavlov-send (view/message {:type :data-grid/selection-cleared
                                           :grid/id grid-id})}
      "Clear"]]))

(def feature
  {:id :selection
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :reads reads
   :lead-column lead-column
   :selection-bar selection-bar})
