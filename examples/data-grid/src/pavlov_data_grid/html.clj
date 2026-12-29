(ns pavlov-data-grid.html
  "The grid's markup."
  (:require [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.cells :as cells]
            [pavlov-data-grid.view :as view]))

(defn- column-classes
  "Numbers line up on the right."
  [{:keys [type class]}]
  [(when (contains? #{:integer :decimal} type) "is-number") class])

(defn- header-cells
  "The rows below the labels, with a cell for each column. A feature that has nothing for
  any column has no row."
  [grid-id {:keys [config features]}]
  (for [header-cell (keep :header-cell features)
        :let [cells (mapv #(header-cell grid-id %) (:columns config))]
        :when (some some? cells)]
    cells))

(defn header-row-count
  "How many rows there are above those of the page. Screen readers count them too."
  [grid-id grid]
  (inc (count (header-cells grid-id grid))))

(defn- make-row->hiccup
  [grid-id {:keys [config cells]}]
  (let [columns (vec (for [[i {:keys [id] :as column}] (map-indexed vector (:columns config))]
                       {:attributes {:class (into ["data-grid__cell"]
                                                  (column-classes column))
                                     :role "gridcell"
                                     :aria-colindex (inc i)
                                     :tabindex -1}
                        :row->content (cells/make-row->content grid-id column
                                                               (get cells id))}))]
    (fn [row row-index]
      [:div {:class "data-grid__row" :aria-rowindex row-index :role "row"}
       (for [{:keys [attributes row->content]} columns]
         [:div attributes (row->content row)])])))

(defn- make-group->hiccup
  "Draw a group: its label and count, and a cell for each column with aggregates. They are
  also beside the label, for when their column is the first. `view/columns-style` shows the
  one or the other."
  [grid-id {:keys [config features]}]
  (let [columns (:columns config)
        column-labels (into {} (map (juxt :id :label)) columns)
        group-label (cells/make-group-label config)
        with-aggregates (vec (for [[i {:keys [aggregates] :as column}]
                                   (map-indexed vector columns)
                                   :when aggregates]
                               (assoc column
                                      :colindex (inc i)
                                      :value->texts
                                      (into {}
                                            (map (juxt identity
                                                       #(cells/make-aggregate->text column %)))
                                            aggregates))))
        texts (fn [{:keys [id aggregates value->texts]} group]
                (for [aggregate (distinct aggregates)
                      :let [value (get group [id aggregate])]
                      :when (some? value)]
                  [:span {:class "data-grid__aggregate"}
                   [:span {:class "data-grid__aggregate-name"} (name aggregate)]
                   " " ((value->texts aggregate) value)]))]
    (fn [address column-id {:keys [value] row-count :count :as group}]
      (let [label (list
                   [:span {:class "data-grid__group-column"} (column-labels column-id)]
                   " "
                   [:span {:class ["data-grid__group-value"
                                   (when (contains? #{nil ""} value) "is-none")]}
                    (group-label column-id value)]
                   " "
                   [:span {:class "data-grid__group-count"}
                    (view/grouped-digits row-count)
                    [:span {:class "data-grid__group-unit"}
                     (if (= 1 row-count) " row" " rows")]])]
        (list
         [:div {:class "data-grid__row data-grid__group-row"
                :role "row"
                :aria-level (dec (count address))}
          [:div {:class "data-grid__group-label"
                 :role "gridcell"
                 :aria-colindex 1
                 :tabindex -1}
           (reduce (fn [label group-heading] (group-heading grid-id address label))
                   label
                   (keep :group-heading features))
           (for [{:keys [id] :as column} with-aggregates]
             [:span {:class "data-grid__first-aggregates" :data-column (name id)}
              (texts column group)])]
          (for [{:keys [id colindex] :as column} with-aggregates]
            [:div {:class (into ["data-grid__cell"] (column-classes column))
                   :data-column (name id)
                   :role "gridcell"
                   :aria-colindex colindex
                   :tabindex -1}
             (texts column group)])]
         (for [group-rows (keep :group-rows features)]
           (group-rows grid-id address)))))))

(defn make-rows->html
  "Return a function that draws rows, or groups. It takes what `core/make-bthreads` says,
  and returns HTML."
  [grid-id grid]
  (let [row->hiccup (make-row->hiccup grid-id grid)
        group->hiccup (make-group->hiccup grid-id grid)
        header-row-count (header-row-count grid-id grid)
        rows-before (some :rows-before (:features grid))
        ;; Its number among all rows, if the page is one of rows. Those of a group have none.
        row-index (fn [parts i]
                    (when (and parts rows-before)
                      (+ header-row-count (rows-before parts) i 1)))]
    (fn [{:keys [address rows group-by offset parts] :or {offset 0}}]
      (chassis/html
       (if group-by
         (map-indexed (fn [i group]
                        (group->hiccup (conj address (+ offset i)) group-by group))
                      rows)
         (map-indexed (fn [i row] (row->hiccup row (row-index parts i))) rows))))))

(defn- headings
  "The row of labels. Features may each put something around a label."
  [grid-id {:keys [config features]}]
  [:div {:class "data-grid__row" :aria-rowindex 1 :role "row"}
   (for [[i {:keys [id label] :as column}] (map-indexed vector (:columns config))]
     [:div (into {:class (into ["data-grid__heading"] (column-classes column))
                  :data-column (name id)
                  :role "columnheader"
                  :aria-colindex (inc i)
                  :tabindex -1}
                 (keep #(% column) (keep :heading-attributes features)))
      (reduce (fn [label heading] (heading grid-id column label))
              label
              (keep :heading features))])])

(defn- header-rows
  "A row below the labels for each feature that wants one."
  [grid-id grid]
  (for [[i cells] (map-indexed vector (header-cells grid-id grid))]
    [:div {:class "data-grid__row data-grid__header-row" :aria-rowindex (+ 2 i) :role "row"}
     (map-indexed (fn [i cell]
                    [:div {:class "data-grid__header-cell"
                           :role "gridcell"
                           :aria-colindex (inc i)}
                     cell])
                  cells)]))

(defn- notice
  "What to say in place of rows. It is always there for screen readers, which
  also hear that the grid is loading."
  [grid-id {:keys [config features]}]
  [:div {:class "data-grid__notice"}
   [:p {:class "data-grid__status" :role "status"} "Loading"]
   [:div {:class "data-grid__notice-controls"}
    [:button {:class "data-grid__button data-grid__retry"
              :type "button"
              :hidden true
              :pavlov-on-click view/message-type
              :pavlov-send (view/message {:type :data-grid/retry-requested
                                          :grid/id grid-id})}
     "Try again"]
    (for [notice-controls (keep :notice-controls features)]
      (notice-controls grid-id config))]])

(defn shell
  "Hiccup for a grid without its rows. They arrive over the WebSocket."
  [grid-id {:keys [config features] :as grid}]
  (let [{:keys [label class columns page-size]} config]
    [:section {:class ["data-grid" class] :data-grid-id (name grid-id)}
     ;; It has only names that `view/html-id?` allows.
     [:style {:class "data-grid__columns-style"}
      (chassis/raw (view/columns-style grid-id columns
                                       (if-let [visible (some :visible-columns features)]
                                         (visible config)
                                         (map :id columns))))]
     (when-let [toolbars (seq (keep #(% grid-id config) (keep :toolbar features)))]
       [:div {:class "data-grid__toolbar"} toolbars])
     [:div {:class "data-grid__frame" :data-state "loading"}
      [:div {:class "data-grid__table"
             :aria-busy "true"
             :aria-colcount (count columns)
             ;; Unknown, until a feature says so.
             :aria-rowcount -1
             :aria-label label
             ;; One with rows inside each other.
             :role (if (some :group? columns) "treegrid" "grid")
             :style (str "--dg-rows: " page-size)}
       [:div (into {:class "data-grid__header" :role "rowgroup"}
                   (map #(% grid-id config))
                   (keep :header-attributes features))
        (headings grid-id grid)
        (header-rows grid-id grid)]
       [:div {:class "data-grid__body" :role "rowgroup"}]]
      (notice grid-id grid)]
     [:footer {:class "data-grid__footer"}
      (for [controls (keep :controls features)]
        (controls grid-id config))]
     ;; Filled in by the browser when it has no connection. It stands apart from what is
     ;; `inert` then.
     [:p {:class "data-grid__connection" :role "status"}]
     ;; What follows the pointer during a drag.
     [:div {:class "data-grid__ghost" :aria-hidden "true" :hidden true}]]))
