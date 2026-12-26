(ns pavlov-web-example.browser-only.routes
  (:require [pavlov-web-example.browser-only.handlers :as handlers]
            [pavlov-web-example.browser-only.websocket :as websocket]
            [pavlov-web-example.origin :as origin]))

(defn get-routes
  [{:keys [allowed-origins]}]
  [["/browser-only"
    {:get (fn [req]
            (handlers/browser-only-shell req))}]
   ["/browser-only-squint"
    {:get (fn [req]
            (handlers/browser-only-shell (assoc req :pavlov/compiler :squint)))}]
   ["/browser-only/ws/"
    {:middleware [[origin/wrap-allowed-origin allowed-origins]]
     :get websocket/handler}]])
