(ns pavlov-data-grid-demo.page
  (:require [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid-demo.data :as data]
            [pavlov-data-grid.grid :as grid]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

;; Configs, which are plain data

(def ^:private regions
  ["us-east" "us-west" "eu-north" "eu-central" "ap-south" "ap-east"])

(def ^:private columns
  ;; Users can group by region and status, and then see the aggregates of the others.
  [{:id :node :label "Node" :class "is-node" :sort? true :max-conditions 2
    :filter #{:contains :not-contains :=}}
   {:id :region :label "Region" :sort? true :group? true :filter #{:in :not-in} :options regions}
   {:id :status :label "Status" :sort? true :group? true :filter #{:=}
    :options ["nominal" "degraded" "critical"]}
   {:id :latency :column :latency_ms :label "Latency (ms)" :format "0.0"
    :aggregates [:avg :max]
    :sort? true :max-conditions 3 :filter #{:between :> :< :empty :not-empty}}
   {:id :packets :label "Packets" :format "#,##0"
    :aggregates [:sum]
    :sort? true :filter #{:between :> :< :=}}
   {:id :seen-at :column :seen_at :label "Last seen" :format "d MMM yyyy, HH:mm:ss"
    :aggregates [:max]
    :sort? true :filter #{:> :< :between}}
   {:id :id :label "Row" :format "#,##0" :sort? true :filter #{:between :=} :hidden? true}])

(def telemetry
  {:label "Telemetry"
   :source {:table :telemetry}
   :row-key [:id]
   :selection {:max 1000}
   :export {:max-rows 100000}
   :columns columns})

(def critical-nodes
  {:label "Critical nodes"
   :source {:sql ["select * from telemetry where status = ?" "critical"]}
   :row-key [:id]
   :selection {:max 1000}
   :export {:max-rows 100000}
   :sort [[:latency :desc]]
   ;; The source has only one status.
   :columns (filterv #(not= :status (:id %)) columns)})

;; Cells that the demo draws itself

(def ^:private highest-latency 127)

(defn- region-cell
  [{:keys [text]}]
  [:button (merge {:class "region"
                   :type "button"
                   :title (str "Show the critical nodes in " text)}
                  (grid/send-on :click {:type :demo/region-picked :region text}))
   text])

(defn- status-cell
  [{:keys [text]}]
  [:span {:class ["status" (str "is-" text)]} text])

(defn- latency-cell
  "Its color is that of the status, which the second grid does not show."
  [{:keys [value text row]}]
  (when value
    [:span {:class ["latency" (str "is-" (:status row))]
            :style (format "--part: %.0f%%" (* 100.0 (/ value highest-latency)))}
     text]))

(def ^:private cells
  {:region {:render region-cell}
   :status {:render status-cell}
   :latency {:render latency-cell :needs #{:status}}})

;; Behavior of the page itself

(defn- set-property
  [selector property value]
  {:selector selector :kind :set :member property :value value})

(def ^:private client-events
  {:demo/theme-picked [[:theme [:enum "cyber" "paper"]]]
   :demo/region-picked [[:region (into [:enum] regions)]]
   :demo/region-cleared []})

(defn- make-theme-bthread []
  (b/scenario
   [{:wait-on #{:demo/theme-picked}}
    (fn [{{:keys [theme]} :event}]
      {:bid {:request #{(view/send-ops
                         [{:selector "html" :kind :call :member "setAttribute"
                           :args ["data-theme" theme]}])}}
       :next-step :first})]))

(defn- region-ops
  [region]
  (cond-> [(set-property ".chip" "textContent" region)
           (set-property ".chip" "hidden" (nil? region))]
    region (conj {:selector "#critical-nodes" :kind :call :member "scrollIntoView"
                  :args [{"behavior" "smooth"}]})))

(defn- make-no-region-bthread
  "Each connection starts without a region. After a lost connection, the page may
  still show one."
  []
  (b/scenario
   [{:wait-on #{:pavlov.web.server/connected}}
    {:request #{(view/send-ops (region-ops nil))}}]))

(defn- make-region-bthread
  "Show the critical nodes of the region that is clicked in the first grid."
  []
  (b/scenario
   [{:wait-on #{:demo/region-picked :demo/region-cleared}}
    (fn [{{:keys [region]} :event}]
      {:bid {:request #{{:type :data-grid/condition-set
                         :grid/id :critical-nodes
                         :id :region
                         :value (when region [:= :region region])}}}
       :state region})
    (fn [{region :state}]
      {:bid {:request #{(view/send-ops (region-ops region))}}
       :next-step :first})]))

(def page
  "The demo's page. The first use creates the data."
  (delay
    (let [options {:datasource @data/datasource :cells cells}]
      (grid/make-page
       {:grids {:telemetry (grid/make-grid telemetry options)
                :critical-nodes (grid/make-grid critical-nodes
                                                (update options :cells dissoc :status))}
        :client-events client-events
        :bthreads (fn [_request]
                    {:demo/theme (make-theme-bthread)
                     :demo/no-region (make-no-region-bthread)
                     :demo/region (make-region-bthread)})}))))

;; Markup

(defn- theme-button
  [theme label]
  [:button (merge {:type "button" :value theme}
                  (grid/send-on :click {:type :demo/theme-picked :theme theme}))
   label])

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
    [:div {:class "page"}
     [:header {:class "masthead"}
      [:div
       [:h1 "Network telemetry"]
       [:p "A million made-up rows in DuckDB. Click a heading to sort, and Shift-click"
        " to sort by several. Group by region and status, and open a group to see what"
        " is in it, or focus on it. Drag a heading to move its column, or its edge to resize"
        " it. Click a region to see its critical nodes. The arrow keys move from cell to cell,"
        " Enter uses one, and Page Down shows more. Check rows, or press the space bar, and copy"
        " them into a spreadsheet, or export them all. The address keeps the view, so you"
        " can share it."]]
      [:div {:class "themes" :role "group" :aria-label "Theme"}
       (theme-button "cyber" "Cyber")
       (theme-button "paper" "Paper")]]
     [:div {:class "section-heading"}
      [:h2 "All nodes"]]
     (grid/shell @page :telemetry)
     [:div {:class "section-heading" :id "critical-nodes"}
      [:h2 "Critical nodes"]
      [:button (merge {:class "chip" :type "button" :hidden true}
                      (grid/send-on :click {:type :demo/region-cleared}))]]
     (grid/shell @page :critical-nodes)]
    [:script {:src "/js/main.js" :type "module"}]]])

(defn render-page
  []
  (str "<!DOCTYPE html>\n" (chassis/html (document))))
