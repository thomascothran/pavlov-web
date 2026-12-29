(ns pavlov-data-grid-demo.page
  (:require [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid-demo.data :as data]
            [pavlov-data-grid.grid :as grid]))

(def ^:private columns
  [{:id :node :label "Node" :sort? true :filter #{:contains :=}}
   {:id :region :label "Region" :sort? true :filter #{:in}
    :options ["us-east" "us-west" "eu-north" "eu-central" "ap-south" "ap-east"]}
   {:id :status :label "Status" :sort? true :filter #{:=}
    :options ["nominal" "degraded" "critical"]}
   {:id :latency :column :latency_ms :label "Latency (ms)" :class "is-number"
    :sort? true :filter #{:between :> :<}}
   {:id :packets :label "Packets" :class "is-number"
    :sort? true :filter #{:between :> :< :=}}
   {:id :seen-at :column :seen_at :label "Last seen"
    :sort? true :filter #{:> :< :between}}])

(def telemetry
  {:label "Telemetry"
   :source {:table :telemetry}
   :row-key [:id]
   :columns columns})

(def critical-nodes
  {:label "Critical nodes"
   :source {:sql ["select * from telemetry where status = ?" "critical"]}
   :row-key [:id]
   :sort [[:latency :desc]]
   ;; The source has only one status.
   :columns (mapv #(if (= :status (:id %)) (dissoc % :sort? :filter :options) %)
                  columns)})

(def page
  "The demo's page. The first use creates the data."
  (delay
    (let [options {:datasource @data/datasource}]
      (grid/make-page
       {:grids {:telemetry (grid/make-grid telemetry options)
                :critical-nodes (grid/make-grid critical-nodes options)}}))))

(defn- document
  []
  [:html {:lang "en"}
   [:head
    [:meta {:charset "utf-8"}]
    [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
    [:title "Pavlov data grid"]
    [:link {:rel "stylesheet" :href "/css/data-grid.css"}]
    [:link {:rel "stylesheet" :href "/css/demo.css"}]]
   [:body
    [:header
     [:h1 "Network telemetry"]
     [:p "A million made-up rows in DuckDB. Click a heading to sort, and Shift-click"
      " to sort by several. The address keeps the view, so you can share it."]]
    [:h2 "All nodes"]
    (grid/shell @page :telemetry)
    [:h2 "Critical nodes"]
    (grid/shell @page :critical-nodes)
    [:script {:src "/js/main.js" :type "module"}]]])

(defn render-page
  []
  (str "<!DOCTYPE html>\n" (chassis/html (document))))
