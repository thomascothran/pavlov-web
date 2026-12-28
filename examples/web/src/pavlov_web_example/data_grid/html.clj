(ns pavlov-web-example.data-grid.html
  "The grid's markup, and the DOM ops that fill it in."
  (:require [dev.onionpancakes.chassis.core :as chassis]))

(defn- cell
  [{:keys [id class]} row]
  [:div {:class ["data-grid__cell" class] :role "gridcell"}
   ;; Chassis escapes a string. It would not escape every kind of value.
   (str (get row id))])

(defn- rows-html
  [columns rows]
  (chassis/html
   (for [row rows]
     [:div {:class "data-grid__row" :role "row"}
      (for [column columns]
        (cell column row))])))

(defn shell
  "Hiccup for a grid without its rows. They arrive over the WebSocket."
  [grid-id {{:keys [label columns]} :config}]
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
   [:p {:class "data-grid__status" :role "status"} "Loading"]])

(defn- selector
  [grid-id class]
  (str "[data-grid-id=\"" (name grid-id) "\"] ." class))

(defn- set-status
  "Ops for the end of a query."
  [grid-id text]
  [{:selector (selector grid-id "data-grid__status")
    :kind :set
    :member "textContent"
    :value text}
   {:selector (selector grid-id "data-grid__table")
    :kind :call
    :member "setAttribute"
    :args ["aria-busy" "false"]}])

(defn make-render
  "Return the functions that `core/make-bthreads` uses to draw `grid`."
  [{{:keys [columns]} :config}]
  {:rows-ops (fn [grid-id rows]
               (into [{:selector (selector grid-id "data-grid__body")
                       :kind :set
                       :member "innerHTML"
                       :value (rows-html columns rows)}]
                     (set-status grid-id (if (seq rows) "" "No rows"))))
   :failure-ops (fn [grid-id]
                  (set-status grid-id "Could not load the rows"))})
