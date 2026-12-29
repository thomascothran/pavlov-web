(ns pavlov-data-grid.html
  "The grid's markup."
  (:require [clojure.string :as str]
            [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.cells :as cells]
            [pavlov-data-grid.view :as view]))

(defn- column-classes
  "Numbers line up on the right."
  [{:keys [type class]}]
  [(when (contains? #{:integer :decimal} type) "is-number") class])

(defn make-rows->html
  "Return a function that takes rows, and returns the HTML of the grid's body."
  [grid-id {:keys [config cells]}]
  (let [columns (vec (for [{:keys [id] :as column} (:columns config)]
                       {:attributes {:class (into ["data-grid__cell"]
                                                  (column-classes column))
                                     :role "gridcell"}
                        :row->content (cells/make-row->content grid-id column
                                                               (get cells id))}))]
    (fn [rows]
      (chassis/html
       (for [row rows]
         [:div {:class "data-grid__row" :role "row"}
          (for [{:keys [attributes row->content]} columns]
            [:div attributes (row->content row)])])))))

(defn- headings
  "The row of labels. Features may each put something around a label."
  [grid-id {:keys [config features]}]
  [:div {:class "data-grid__row" :role "row"}
   (for [{:keys [id label] :as column} (:columns config)]
     [:div {:class (into ["data-grid__heading"] (column-classes column))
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
     [:div {:class "data-grid__frame" :data-state "loading"}
      [:div {:class "data-grid__table"
             :aria-busy "true"
             :aria-colcount (count columns)
             :aria-label label
             :role "grid"
             :style (str "--dg-columns: " (str/join " " (map width columns))
                         "; --dg-rows: " page-size)}
       [:div {:class "data-grid__header" :role "rowgroup"}
        (headings grid-id grid)
        (header-rows grid-id grid)]
       [:div {:class "data-grid__body" :role "rowgroup"}]]
      (notice grid-id grid)]
     [:footer {:class "data-grid__footer"}
      (for [controls (keep :controls features)]
        (controls grid-id config))]]))
