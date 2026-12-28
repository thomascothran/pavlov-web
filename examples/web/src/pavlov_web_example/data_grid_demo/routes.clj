(ns pavlov-web-example.data-grid-demo.routes
  (:require [pavlov-web-example.data-grid-demo.page :as page]
            [pavlov-web-example.data-grid.grid :as grid]
            [pavlov-web-example.origin :as origin]))

(defn- html-response
  [options]
  {:status 200
   :headers {"content-type" "text/html; charset=utf-8"}
   :body (page/render-page options)})

(defn get-routes
  [{:keys [allowed-origins]}]
  [["/data-grid"
    {:get (fn [_request]
            (html-response {}))}]
   ["/data-grid-squint"
    {:get (fn [_request]
            (html-response {:script-src "/js-squint/main.js"
                            :script-type "module"}))}]
   ["/data-grid/ws/"
    {:middleware [[origin/wrap-allowed-origin allowed-origins]]
     :get (fn [request]
            ((grid/websocket-handler @page/page) request))}]])
