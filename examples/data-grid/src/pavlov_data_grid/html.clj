(ns pavlov-data-grid.html
  "The grid's markup."
  (:require [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.view :as view]))

(defn- cell
  [{:keys [id class]} row]
  [:div {:class ["data-grid__cell" class] :role "gridcell"}
   ;; Chassis escapes a string. It would not escape every kind of value.
   (str (get row id))])

(defn make-rows->html
  "Return a function that takes rows, and returns the HTML of the grid's body."
  [{{:keys [columns]} :config}]
  (fn [rows]
    (chassis/html
     (for [row rows]
       [:div {:class "data-grid__row" :role "row"}
        (for [column columns]
          (cell column row))]))))

(defn shell
  "Hiccup for a grid without its rows. They arrive over the WebSocket."
  [grid-id {:keys [config features]}]
  (let [{:keys [label columns]} config]
    [:section {:class "data-grid" :data-grid-id (name grid-id)}
     [:div {:class "data-grid__table"
            :aria-busy "true"
            :aria-colcount (count columns)
            :aria-label label
            :role "grid"
            :style (str "--dg-columns: repeat(" (count columns) ", minmax(0, 1fr))")}
      [:div {:class "data-grid__header" :role "rowgroup"}
       [:div {:class "data-grid__row" :role "row"}
        (for [{:keys [label class]} columns]
          [:div {:class ["data-grid__heading" class] :role "columnheader"} label])]]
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
