(ns pavlov-data-grid-demo.layout
  "What the demo's pages have in common: the document around the grids, and the switch
  between the themes."
  (:require [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.grid :as grid]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn set-property
  [selector property value]
  {:selector selector :kind :set :member property :value value})

(def client-events
  {:demo/theme-picked [[:theme [:enum "cyber" "paper"]]]})

(defn make-theme-bthread []
  (b/scenario
   [{:wait-on #{:demo/theme-picked}}
    (fn [{{:keys [theme]} :event}]
      {:bid {:request #{(view/send-ops
                         [{:selector "html" :kind :call :member "setAttribute"
                           :args ["data-theme" theme]}])}}
       :next-step :first})]))

(defn- theme-button
  [theme label]
  [:button (merge {:type "button" :value theme}
                  (grid/send-on :click {:type :demo/theme-picked :theme theme}))
   label])

(def ^:private pages
  [["/" "Telemetry"] ["/orders" "Orders"]])

(defn render
  "HTML of a page. The bundle opens the WebSocket at `:ws-path`."
  [{:keys [heading intro path ws-path theme]} & content]
  (str
   "<!DOCTYPE html>\n"
   (chassis/html
    [:html {:lang "en" :data-theme theme}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      [:title (str heading " · Pavlov data grid")]
      [:link {:rel "stylesheet" :href "/css/data-grid.css"}]
      [:link {:rel "stylesheet" :href "/css/demo.css"}]]
     [:body {:data-ws-path ws-path}
      [:div {:class "page"}
       [:header {:class "masthead"}
        [:div
         [:h1 heading]
         [:p intro]]
        [:div {:class "masthead-controls"}
         [:nav {:class "pages" :aria-label "Demos"}
          (for [[href label] pages]
            [:a {:href href :aria-current (when (= path href) "page")} label])]
         [:div {:class "themes" :role "group" :aria-label "Theme"}
          (theme-button "cyber" "Cyber")
          (theme-button "paper" "Paper")]]]
       content]
      [:script {:src "/js/main.js" :type "module"}]]])))
