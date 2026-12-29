(ns pavlov-data-grid.html
  "The grid's markup."
  (:require [clojure.string :as str]
            [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.view :as view]))

(defn- text
  [value]
  (cond-> (str value)
    ;; Java adds a fraction even to a whole second.
    (instance? java.sql.Timestamp value) (str/replace #"\.0$" "")))

(defn- cell
  [{:keys [id class]} row]
  [:div {:class ["data-grid__cell" class] :role "gridcell"}
   ;; Chassis escapes a string. It would not escape every kind of value.
   (text (get row id))])

(defn make-rows->html
  "Return a function that takes rows, and returns the HTML of the grid's body."
  [{{:keys [columns]} :config}]
  (fn [rows]
    (chassis/html
     (for [row rows]
       [:div {:class "data-grid__row" :role "row"}
        (for [column columns]
          (cell column row))]))))

(defn- headings
  "The row of labels. Features may each put something around a label."
  [grid-id {:keys [config features]}]
  [:div {:class "data-grid__row" :role "row"}
   (for [{:keys [id label class] :as column} (:columns config)]
     [:div {:class ["data-grid__heading" class]
            :data-column (name id)
            :role "columnheader"}
      (reduce (fn [label heading] (heading grid-id column label))
              label
              (keep :heading features))])])

(defn- header-rows
  "A row below the labels for each feature that wants one."
  [grid-id {:keys [config features]}]
  (for [header-cell (keep :header-cell features)
        :let [cells (mapv #(header-cell grid-id %) (:columns config))]
        :when (some some? cells)]
    [:div {:class "data-grid__row data-grid__header-row" :role "row"}
     (for [cell cells]
       [:div {:class "data-grid__header-cell" :role "gridcell"} cell])]))

(defn- width
  "A column's `grid-template-columns`. The browser's control for a date and time
  needs more room than others."
  [{:keys [type]}]
  (if (= :timestamp type)
    "minmax(var(--dg-timestamp-min-width), 1fr)"
    "minmax(var(--dg-column-min-width), 1fr)"))

(defn shell
  "Hiccup for a grid without its rows. They arrive over the WebSocket."
  [grid-id {:keys [config features] :as grid}]
  (let [{:keys [label columns]} config]
    [:section {:class "data-grid" :data-grid-id (name grid-id)}
     [:div {:class "data-grid__table"
            :aria-busy "true"
            :aria-colcount (count columns)
            :aria-label label
            :role "grid"
            :style (str "--dg-columns: " (str/join " " (map width columns)))}
      [:div {:class "data-grid__header" :role "rowgroup"}
       (headings grid-id grid)
       (header-rows grid-id grid)]
      [:div {:class "data-grid__body" :role "rowgroup"}]]
     [:footer {:class "data-grid__footer"}
      (for [{:keys [controls]} features
            :when controls]
        (controls grid-id config))
      [:p {:class "data-grid__status" :role "status"} "Loading"]
      [:button {:class "data-grid__button data-grid__retry"
                :type "button"
                :hidden true
                :pavlov-on-click view/message-type
                :pavlov-send (view/message {:type :data-grid/retry-requested
                                            :grid/id grid-id})}
       "Try again"]]]))
