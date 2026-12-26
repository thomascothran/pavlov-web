(ns pavlov-web-example.game-of-life.routes
  (:require [pavlov-web-example.game-of-life.handlers :as handlers]
            [pavlov-web-example.game-of-life.websocket :as websocket]
            [pavlov-web-example.origin :as origin]))

(defn get-routes
  [{:keys [allowed-origins]}]
  [["/game-of-life"
    {:get (fn [req]
            (handlers/game-of-life-shell req))}]
   ["/game-of-life-squint"
    {:get (fn [req]
            (handlers/game-of-life-shell (assoc req :pavlov/compiler :squint)))}]
   ["/game-of-life/ws/"
    {:middleware [[origin/wrap-allowed-origin allowed-origins]]
     :get websocket/handler}]])
