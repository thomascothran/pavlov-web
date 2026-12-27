(ns tech.thomascothran.pavlov.web.server.ring-websocket
  (:require [clojure.edn :as edn]
            [tech.thomascothran.pavlov.web.server :as server]))

(def ^:private shared-bridge-opt-keys
  [:connect! :send! :close! :encode :decode :!websocket])

(defn- make-bridge-opts
  "Returns only the shared bridge options exposed past the Ring adapter seam."
  [opts bridge-send!]
  (cond-> (select-keys opts shared-bridge-opt-keys)
    bridge-send! (assoc :send! bridge-send!)))

(defn make-ring-websocket-adapter
  "Builds a thin Ring websocket adapter around the shared server bridge seam.

  Ring owns websocket lifecycle delivery, so this adapter keeps listener wiring
  local: it captures the runtime websocket handle, maintains `:!websocket`, and
  submits the shared Pavlov bridge events directly.

  Payloads are EDN unless `:encode` or `:decode` is given. A decoded event is only
  data from a client, so check it before acting on it.

  It answers each heartbeat with a heartbeat, so that the browser can tell a
  quiet connection from a dead one. The program does not see them. If the answer
  cannot be sent, `:on-error!` is called with the websocket and the error."
  [opts]
  (let [!websocket (atom nil)
        submit-event! (get opts :submit-event!)
        _ (assert (fn? submit-event!))
        encode (or (get opts :encode) pr-str)
        decode (or (get opts :decode) edn/read-string)
        send-websocket! (get opts :send-websocket!)
        _ (assert (fn? send-websocket!))
        on-error! (or (:on-error! opts) (constantly :error))
        bridge-send! (or (:send! opts)
                         (when send-websocket!
                           (fn
                             ([payload]
                              (when-let [websocket @!websocket]
                                (send-websocket! websocket payload)))
                             ([websocket payload]
                              (send-websocket! websocket payload)))))
        answer-heartbeat! (fn [websocket]
                            (try
                              (bridge-send! websocket (encode {:type server/heartbeat-type}))
                              (catch Throwable error
                                (on-error! websocket error))))]
    {:listener {:on-open (fn [websocket]
                           (reset! !websocket websocket)
                           (submit-event! {:type :pavlov.web.server/connected}))
                 :on-message (fn [websocket raw-payload]
                               (let [event (decode raw-payload)]
                                 (if (server/heartbeat? event)
                                   (answer-heartbeat! websocket)
                                   (submit-event! {:type :pavlov.web.server/event-received
                                                   :event event}))))
                :on-close (fn [_websocket _status-code _reason]
                            (reset! !websocket nil)
                            (submit-event! {:type :pavlov.web.server/disconnected}))
                :on-error (fn [websocket error]
                            (on-error! websocket error))}
     :bridge-opts (make-bridge-opts (assoc opts
                                           :encode encode
                                           :decode decode
                                           :!websocket !websocket)
                                    bridge-send!)}))
