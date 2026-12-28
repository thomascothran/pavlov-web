(ns pavlov-web-example.data-grid-demo.page
  (:require [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-web-example.data-grid-demo.data :as data]
            [pavlov-web-example.data-grid.grid :as grid]))

(def ^:private columns
  [{:id :node :label "Node"}
   {:id :region :label "Region"}
   {:id :status :label "Status"}
   {:id :latency :column :latency_ms :label "Latency (ms)" :class "is-number"}
   {:id :packets :label "Packets" :class "is-number"}
   {:id :seen-at :column :seen_at :label "Last seen"}])

(def telemetry
  {:label "Telemetry"
   :source {:table :telemetry}
   :row-key [:id]
   :columns columns
   :page-size 50})

(def critical-nodes
  {:label "Critical nodes"
   :source {:sql ["select * from telemetry where status = ?" "critical"]}
   :row-key [:id]
   :columns columns
   :page-size 50})

(def page
  "The demo's page. The first use creates the data."
  (delay
    (let [options {:datasource @data/datasource}]
      (grid/make-page
       {:grids {:telemetry (grid/make-grid telemetry options)
                :critical-nodes (grid/make-grid critical-nodes options)}}))))

(defn- document
  [{:keys [script-src script-type]
    :or {script-src "/js/main.js"}}]
  [:html {:lang "en"}
   [:head
    [:meta {:charset "utf-8"}]
    [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
    [:title "Pavlov data grid"]
    [:link {:rel "stylesheet" :href "/css/data-grid.css"}]
    [:link {:rel "stylesheet" :href "/css/data-grid-demo.css"}]]
   [:body {:data-pavlov-page "data-grid"}
    [:h1 "Network telemetry"]
    [:h2 "All nodes"]
    (grid/shell @page :telemetry)
    [:h2 "Critical nodes"]
    (grid/shell @page :critical-nodes)
    [:script (cond-> {:src script-src}
               script-type (assoc :type script-type))]]])

(defn render-page
  [options]
  (str "<!DOCTYPE html>\n" (chassis/html (document options))))
