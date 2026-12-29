(ns pavlov-data-grid.client
  "The browser's side of a page of grids. Compiled with Squint, which has no
  keywords: they are strings here, and in the events sent to the server."
  (:require [pavlov-data-grid.client.forward-events :as forward-events]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.web.client.websocket-connection :as websocket-connection]
            [tech.thomascothran.pavlov.web.dom :as dom]))

(defn- make-server-events-bthread
  "Request each event that the server sends, which are mostly DOM ops."
  []
  (b/step
   (fn [_state event]
     [nil (cond-> {:wait-on #{:pavlov.web.server/event-received}}
            (= :pavlov.web.server/event-received (:type event))
            (assoc :request #{(:event event)}))])))

(defn init!
  "Connect the page to its server at `:ws-path`. Return a function that closes
  the connection and stops listening to the page."
  [{:keys [ws-path]}]
  (let [!program (atom nil)
        submit! (fn [event] (bp/submit-event! @!program event))
        {:keys [bridge-bthread start! cleanup!]}
        (websocket-connection/make-browser-websocket-connection!
         {:ws-path ws-path
          :submit! submit!
          :heartbeat-interval-ms 20000})]
    (reset! !program
            (bp/make-program!
             {:dom-op (dom/make-dom-op-bthread #(.querySelectorAll js/document %))
              :dom-event-redirect (dom/make-dom-event-redirect-bthread)
              :forward-events (forward-events/make-forward-events-bthread)
              :server-events (make-server-events-bthread)
              :server-bridge bridge-bthread}))
    (start!)
    (let [detach! (dom/attach-dom-events! {:submit! submit!})]
      (fn []
        (detach!)
        (cleanup!)))))
