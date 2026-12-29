(ns pavlov-data-grid.features.columns
  "Which columns show, and in which order.

  Two bthreads: `columns` decides, and `column-marks` shows it. Every row has the cells of
  all columns, and a style sheet of the grid's own says where they go. So a change needs no
  query, and leaves open groups and what the user types in a filter as they are.

  The widths are the browser's. See `pavlov-data-grid.client.resize-column`."
  (:require [clojure.string :as str]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:column [[:hidden? {:optional true} :boolean]]})

(defn- check
  [{:keys [columns]}]
  (when (every? :hidden? columns)
    "every column is :hidden?"))

(defn- client-events
  [{:keys [columns]}]
  (let [column [:column (into [:enum] (map :id) columns)]]
    {;; Dropped before another column, or as the last.
     :data-grid/column-moved [column
                              [:before {:optional true}
                               [:maybe (into [:enum] (map :id) columns)]]]
     ;; One place to the left or to the right.
     :data-grid/column-shifted [column [:by [:enum -1 1]]]
     ;; With `:heading?`, from the menu of its own heading.
     :data-grid/column-hidden [column [:heading? {:optional true} :boolean]]
     :data-grid/column-shown [column]}))

(defn- default-visible
  [{:keys [columns]}]
  (into [] (comp (remove :hidden?) (map :id)) columns))

(defn- insert-before
  "Put a column before another, or last if that is nil."
  [order column before]
  (let [[earlier later] (split-with #(not= before %) (remove #{column} order))]
    (vec (concat earlier [column] later))))

(defn- visible
  [{:keys [order hidden]}]
  (into [] (remove hidden) order))

(defn- shift
  "The order with a column on the other side of the visible one beside it."
  [{:keys [order] :as state} column by]
  (let [shown (visible state)
        place (first (keep-indexed (fn [i id] (when (= column id) i)) shown))
        neighbor (when place (get shown (+ place by)))]
    (cond
      (nil? neighbor) order
      (neg? by) (insert-before order column neighbor)
      :else (insert-before order column
                           (second (drop-while #(not= neighbor %)
                                               (remove #{column} order)))))))

(defn- with-visible
  "The state in which only `ids` show, in that order. Each of the others is after the one
  that it follows in the config, which is where it appears if the user shows it."
  [{:keys [columns]} ids]
  (let [all (mapv :id columns)
        others (remove (set ids) all)]
    {:hidden (set others)
     :order (reduce (fn [order id]
                      (let [previous (last (take-while #(not= id %) all))
                            [earlier later] (split-with #(not= previous %) order)]
                        (if previous
                          (vec (concat earlier [previous id] (rest later)))
                          (into [id] order))))
                    (vec ids)
                    others)}))

(defn- restore
  "The columns of a restored view. Leave out what the config does not have."
  [config event]
  (let [ids (into {} (map (juxt (comp name :id) :id)) (:columns config))
        [text] (view/param-values event "columns")
        shown (into [] (comp (keep ids) (distinct)) (when text (str/split text #"\.")))]
    (with-visible config (if (seq shown) shown (default-visible config)))))

(defn- params
  "What a link has, which is nothing for the config's own columns."
  [config shown]
  (if (= shown (default-visible config))
    []
    [["columns" (str/join "." (map name shown))]]))

(defn- change
  [{:keys [order hidden] :as state} config {:keys [column before by] :as event}]
  (case (:type event)
    :data-grid/column-moved
    (cond-> state
      (not= column before) (assoc :order (insert-before order column before)))

    :data-grid/column-shifted
    (assoc state :order (shift state column by))

    ;; Something must be left.
    :data-grid/column-hidden
    (cond-> state
      (not= [column] (visible state)) (assoc :hidden (conj hidden column)))

    :data-grid/column-shown
    (assoc state :hidden (disj hidden column))

    :data-grid/view-restored
    (assoc (restore config event) :announced nil)

    ;; Our own announcement.
    :data-grid/part-changed
    (assoc state :announced (:value event))

    state))

(defn- make-columns-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [announced] :as state}
           (change (or state (with-visible config (default-visible config))) config event)
           shown (visible state)]
       [state
        (cond-> {:wait-where {:data-grid/column-moved {:grid/id grid-id}
                              :data-grid/column-shifted {:grid/id grid-id}
                              :data-grid/column-hidden {:grid/id grid-id}
                              :data-grid/column-shown {:grid/id grid-id}
                              :data-grid/view-restored {:grid/id grid-id}}}
          ;; It affects nothing that a query needs, as every row has all columns.
          (not= shown announced)
          (assoc :request #{(view/part-changed grid-id :columns shown #{}
                                               (params config shown))}))]))))

(defn- column-ops
  "Show the columns, and in the menus what can be done with them."
  [grid-id {:keys [columns] :as config} shown]
  (let [only (when (= 1 (count shown)) (first shown))
        shown? (set shown)
        event (fn [event-type id & {:as more}]
                (merge {:type event-type :grid/id grid-id :column id} more))]
    (concat
     [(view/set-property grid-id "data-grid__columns-style" "textContent"
                         (view/columns-style grid-id config shown))
      (view/set-property grid-id "data-grid__columns-count" "textContent"
                         (if (= (count shown) (count columns))
                           ""
                           (str (count shown) " of " (count columns))))]
     (mapcat (fn [{:keys [id]}]
               (let [class #(view/column-class % id)]
                 (concat
                  [(view/set-property grid-id (class "data-grid__column-option")
                                      "checked" (contains? shown? id))
                   (view/set-property grid-id (class "data-grid__column-option")
                                      "disabled" (= only id))
                   (view/set-attribute grid-id (class "data-grid__column-option")
                                       "pavlov-send"
                                       (view/message
                                        (event (if (shown? id)
                                                 :data-grid/column-hidden
                                                 :data-grid/column-shown)
                                               id)))]
                  (view/button-ops grid-id (class "data-grid__move-left")
                                   (when-not (= id (first shown))
                                     (event :data-grid/column-shifted id :by -1)))
                  (view/button-ops grid-id (class "data-grid__move-right")
                                   (when-not (= id (peek shown))
                                     (event :data-grid/column-shifted id :by 1)))
                  (view/button-ops grid-id (class "data-grid__hide-column")
                                   (when-not (= only id)
                                     (event :data-grid/column-hidden id
                                            :heading? true))))))
             columns))))

(defn- make-marks-bthread
  "Its priority is below that of `columns`, so that a click is drawn once, as it ends."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [shown drawn connected? heading-hidden?] :as state}
           (cond-> (or state {:shown nil :drawn nil :connected? false
                              :heading-hidden? false})
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (= :data-grid/part-changed (:type event))
             (assoc :shown (:value event))

             ;; Its checkbox has changed, also if the last column has to stay.
             (= :data-grid/column-hidden (:type event))
             (assoc :drawn nil :heading-hidden? (boolean (:heading? event)))

             ;; Our own request, so the browser has the columns as they are now.
             (= :pavlov.web.server/send-event (:type event))
             (as-> state (assoc state :drawn (:shown state) :heading-hidden? false)))]
       [state
        (cond-> {:wait-on #{:pavlov.web.server/connected}
                 :wait-where {:data-grid/part-changed {:grid/id grid-id :part :columns}
                              :data-grid/column-hidden {:grid/id grid-id}}
                 :priority -1}
          (and connected? shown (not= shown drawn))
          (assoc :request
                 #{(view/send-ops
                    (cond-> (vec (column-ops grid-id config shown))
                      ;; The keyboard goes on where the column can be shown again.
                      heading-hidden?
                      (conj {:selector (view/selector grid-id "data-grid__choose-columns")
                             :kind :call
                             :member "focus"
                             :args []})))}))]))))

(defn- make-bthreads
  [grid-id config]
  {:columns (make-columns-bthread grid-id config)
   :column-marks (make-marks-bthread grid-id config)})

;; Markup

(defn- header-attributes
  "A heading can be dropped anywhere on the header."
  [grid-id {:keys [columns]}]
  (assoc (view/drop-attributes {:type :data-grid/column-moved :grid/id grid-id})
         :pavlov-accepts (view/accepts (map :id columns))))

(def ^:private width-step
  "In pixels, for the menu."
  24)

(defn- heading
  "Add a menu, and an edge to drag, to a label. `column-ops` says what the menu's first and
  last buttons send. The others are for the browser alone."
  [grid-id {:keys [id label]} content]
  (let [column (name id)
        menu-id (str "data-grid-" (name grid-id) "-" column "-column-menu")
        anchor (str "--" menu-id)
        item (fn [class text attributes]
               [:button (merge {:class ["data-grid__menu-item" class]
                                :type "button"
                                :data-column column}
                               attributes)
                text])]
    (list
     [:div {:class "data-grid__heading-label"} content]
     [:button {:class "data-grid__heading-menu-button"
               :type "button"
               :aria-label (str "Menu of the column " label)
               :title "Move, resize or hide"
               :popovertarget menu-id
               :style (str "anchor-name: " anchor)}
      [:span {:aria-hidden "true"} "⋮"]]
     [:div {:class "data-grid__menu data-grid__heading-menu"
            :id menu-id
            :popover "auto"
            :role "group"
            :aria-label (str "Column " label)
            :style (str "position-anchor: " anchor)}
      (item "data-grid__move-left" "Move left" {:aria-disabled "true"})
      (item "data-grid__move-right" "Move right" {:aria-disabled "true"})
      [:hr]
      (item nil "Wider" {:pavlov-resize-by width-step})
      (item nil "Narrower" {:pavlov-resize-by (- width-step)})
      (item nil "Automatic width" {:pavlov-resize-reset ""})
      [:hr]
      (item "data-grid__hide-column" "Hide" {:aria-disabled "true"
                                             :popovertarget menu-id
                                             :popovertargetaction "hide"})]
     [:div {:class "data-grid__resize"
            :aria-hidden "true"
            :title "Drag to resize. Double-click for the automatic width"
            :pavlov-resize column}])))

(defn- controls
  "The list of all columns, to hide and show them."
  [grid-id {:keys [columns]}]
  (let [menu-id (str "data-grid-" (name grid-id) "-columns")
        anchor (str "--" menu-id)]
    [:div {:class "data-grid__columns-control"}
     [:button {:class "data-grid__button data-grid__choose-columns"
               :type "button"
               :popovertarget menu-id
               :style (str "anchor-name: " anchor)}
      "Columns " [:span {:class "data-grid__columns-count"}]]
     [:div {:class "data-grid__menu data-grid__options"
            :id menu-id
            :popover "auto"
            :role "group"
            :aria-label "Columns to show"
            :style (str "position-anchor: " anchor)}
      (for [{:keys [id label hidden?]} columns]
        [:label
         [:input {:class "data-grid__option data-grid__column-option"
                  :type "checkbox"
                  :data-column (name id)
                  :checked (not hidden?)
                  :autocomplete "off"
                  :pavlov-on-change view/message-type}]
         " " label])]]))

(defn- only-visible
  "For rows that leave the grid: only the columns that show, in their order."
  [query shown config]
  (assoc query
         :result {:keys shown}
         :select (mapv #(view/column-name (view/find-column config %)) shown)))

(def feature
  {:id :columns
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :all-rows-sql {:columns only-visible}
   :visible-columns default-visible
   :header-attributes header-attributes
   :heading-attributes view/drag-attributes
   :heading heading
   :controls controls})
