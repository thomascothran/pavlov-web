(ns pavlov-data-grid.connection
  "One bprogram for each WebSocket. This namespace knows nothing of grids."
  (:require [ring.websocket]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.web.server :as server]
            [tech.thomascothran.pavlov.web.server.ring-websocket :as ring-websocket]))

(defn make-handler
  "Return a Ring handler that gives each WebSocket a bprogram of its own. The
  program starts when the socket opens and stops when it closes.

  - `:make-bthreads` takes the Ring request and returns `{name bthread}`. The
    name `:pavlov.web.server/bridge` is taken.
  - `:parse-event` takes a client's message and returns the event it may cause,
    or nil to drop it. A client can send anything, so this decides what the
    program sees of it.
  - `:make-subscribers` takes the Ring request and returns a map of subscribers,
    as for `bp/make-program!`."
  [{:keys [make-bthreads parse-event make-subscribers]}]
  (fn [request]
    (let [!program (atom nil)
          submit! (fn [event] (bp/submit-event! @!program event))
          {:keys [listener bridge-opts]}
          (ring-websocket/make-ring-websocket-adapter
           {:submit-event!
            (fn [event]
              (if (= :pavlov.web.server/event-received (:type event))
                (some-> (parse-event (:event event)) submit!)
                (submit! event)))
            :send-websocket! (fn [websocket payload]
                               (ring.websocket/send websocket payload))})
          start! (fn []
                   (bp/make-program!
                    (assoc (make-bthreads request)
                           :pavlov.web.server/bridge
                           (server/make-server-bridge-bthread submit! bridge-opts))
                    {:subscribers (make-subscribers request)}))]
      {:ring.websocket/listener
       (assoc listener
              :on-open (fn [websocket]
                         (reset! !program (start!))
                         ((:on-open listener) websocket))
              :on-close (fn [websocket status-code reason]
                          ((:on-close listener) websocket status-code reason)
                          (bp/stop! @!program)))})))
