(ns tech.thomascothran.pavlov.web.server
  (:require [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.event :as event]))

(def heartbeat-type :pavlov.web.server/heartbeat)

(defn heartbeat?
  [event]
  (= heartbeat-type (or (:type event)
                        (some-> event event/type))))

(def ^:private idle-bid
  {:wait-on #{:pavlov.web.server/connected
              :pavlov.web.server/disconnected
              :pavlov.web.server/send-event}})

(defn- bridge-bid
  "Request `failure` until it is selected. Another send would replace this bid
  and lose the failure, so sends are blocked in the meantime."
  [failure]
  (cond-> idle-bid
    failure (assoc :request #{failure}
                   :block #{:pavlov.web.server/send-event})))

(defn- warn-unreported-failure!
  "Leaves out the event's contents, which can hold anything a user typed."
  [send-event reason]
  (let [message (str "[pavlov.web.server] event not sent, and no"
                     " :on-send-failure-type given. type="
                     (some-> (:event send-event) event/type)
                     " reason=" reason)]
    #?(:clj (binding [*out* *err*] (println message))
       :cljs (.warn js/console message))))

(defn- send-failure
  "The event to request for a failed send, or nil if the sender named none."
  [send-event reason error]
  (if-let [failure-type (:on-send-failure-type send-event)]
    (cond-> {:type failure-type
             :event (:event send-event)
             :reason reason}
      error (assoc :error {:message (ex-message error)}))
    (warn-unreported-failure! send-event reason)))

(defn- try-send!
  "Send the event. Return nil, or the event to request if it was not sent."
  [encode send! !websocket connected? send-event]
  (if-not connected?
    (send-failure send-event :disconnected nil)
    (try
      (let [encoded-event (encode (:event send-event))]
        (if (some? !websocket)
          (send! @!websocket encoded-event)
          (send! encoded-event))
        nil)
      (catch #?(:clj Throwable :cljs :default) error
        (send-failure send-event :send-error error)))))

(defn make-server-bridge-bthread
  "Creates a transport-agnostic bridge bthread for one remote connection.

   This function keeps the shared one-connection bridge behavior in one place so
   application bthreads can react to lifecycle, outbound sends, and inbound
   receipts through Pavlov events instead of transport APIs. Host-specific
   adapters own bootstrap and runtime wiring around that behavior.

   `submit-event!` is how host-owned transport callbacks feed lifecycle and
   inbound-message events back into the program. The options map injects transport-specific
   operations: optional `connect!` is accepted for hosts that still start the
   transport from adapter code, `send!` delivers encoded outbound payloads,
   `encode` turns semantic outbound events into wire payloads, and `decode`
   turns inbound payloads into semantic events. `close!` is accepted for
   interface compatibility even though this bridge does not currently call it.

  Behavior:
  - Starts disconnected, and follows `:pavlov.web.server/connected` and
    `:pavlov.web.server/disconnected`.
  - Handles `:pavlov.web.server/send-event` by encoding `(:event incoming-event)`
    and passing the payload to `send!`.
  - Sends are not blocked or kept while disconnected: they fail at once. The
    sender decides what follows. If its event has `:on-send-failure-type`, the
    bridge requests
    `{:type on-send-failure-type :event event :reason reason}`,
    where `reason` is `:disconnected`, or `:send-error` if `encode` or `send!`
    threw. A `:send-error` also has `:error {:message message}`.
  - Further sends are blocked until that failure event is selected.

  Example:
  (make-server-bridge-bthread
    submit-event!
    {:connect! connect!
     :send! send!
     :encode encode
     :decode decode})"
  [_submit-event! {:keys [send! encode !websocket]}]
  (b/step
   (fn [{:keys [connected? failure]} incoming-event]
     (let [state (case (some-> incoming-event event/type)
                   :pavlov.web.server/connected
                   {:connected? true :failure failure}

                   :pavlov.web.server/disconnected
                   {:connected? false :failure failure}

                   :pavlov.web.server/send-event
                   {:connected? connected?
                    :failure (try-send! encode send! !websocket connected?
                                        incoming-event)}

                   ;; Initialization, or the failure event was selected.
                   {:connected? (boolean connected?) :failure nil})]
       [state (bridge-bid (:failure state))]))))
