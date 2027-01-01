(ns pavlov-web-example.client.runtime
  (:require [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.web.dom :as dom]
            [tech.thomascothran.pavlov.web.client.websocket-connection :as websocket-connection]))

(defn log-server-messages
  "Subscriber that prints the type of each event going to or coming from the
  server. It leaves out the contents, which can hold anything a user typed."
  [event _program]
  (when-let [direction (case (:type event)
                         :pavlov.web.server/send-event "sending"
                         :pavlov.web.server/event-received "received"
                         nil)]
    (.log js/console (str "[pavlov-web-example.client] " direction " "
                          (:type (:event event))))))

(def ^:private manager-option-keys
  [:encode
   :decode
   :reconnect-delays-ms
   :set-timeout!
   :clear-timeout!
   :heartbeat-interval-ms
   :set-interval!
   :clear-interval!
   :add-pagehide-listener!
   :add-pageshow-listener!])

(defn- with-supplied-manager-options
  [connection-opts runtime-opts]
  (reduce (fn [opts k]
            (if (contains? runtime-opts k)
              (assoc opts k (get runtime-opts k))
              opts))
          connection-opts
          manager-option-keys))

(defn make-forward-events-bthread
  "Send each forwarded event to the server, in order. If one is not sent, keep it
  and any later ones until the connection is back. An event that cannot be
  encoded is dropped, because it would fail again and hold up the rest."
  [forwarded-events forwarded-event->server-event]
  (let [wait-on (into #{:pavlov.web.server/connected
                        :pavlov.web.server/send-event
                        ::not-sent}
                      forwarded-events)]
    ;; b/step, not b/scenario: while one event is being sent, more can be
    ;; forwarded, the send can fail, and the connection can come back, in any
    ;; order, so there is no sequence to tell.
    (b/step
     (fn [state event]
       (let [{:keys [unsent] :as state} (or state {:unsent [] :offline? false})
             state' (cond
                      (contains? forwarded-events (:type event))
                      (assoc state :unsent
                             (conj unsent (forwarded-event->server-event event)))

                      ;; Our own request was selected, so the bridge has tried it.
                      (= ::not-sent (:on-error-event-type event))
                      (assoc state :unsent (vec (rest unsent)))

                      (and (= ::not-sent (:type event))
                           (= :encode-error (:reason event)))
                      (do
                        (.error js/console
                                (str "[pavlov-web-example.client] dropped "
                                     (:type (:event event)) ": "
                                     (:message (:error event))))
                        state)

                      (= ::not-sent (:type event))
                      {:unsent (into [(:event event)] unsent) :offline? true}

                      (= :pavlov.web.server/connected (:type event))
                      (assoc state :offline? false)

                      :else state)]
         [state'
          (cond-> {:wait-on wait-on}
            (and (seq (:unsent state')) (not (:offline? state')))
            (assoc :request #{{:type :pavlov.web.server/send-event
                               :event (first (:unsent state'))
                               :on-error-event-type ::not-sent}}))])))))

(defn- make-server-event-received-bthread
  "Request each event that the server sends."
  []
  (b/scenario
   ;; One step, so that it still hears the server while its own request is
   ;; blocked.
   [(fn [{:keys [event]}]
      {:bid (cond-> {:wait-on #{:pavlov.web.server/event-received}}
              (= :pavlov.web.server/event-received (:type event))
              (assoc :request #{(:event event)}))
       :next-step :current})]))

(defn make-bridged-program!
  "Compose the example browser program from app, DOM, and manager bridge bthreads.

  The runtime owns app/page composition and example forwarded-event policy. The
  websocket connection manager supplies `:bridge-bthread`; when omitted, no bridge
  bthread is installed here.

  `:forwarded-events` names the events sent to the server. They are sent whole,
  because the server must choose and check the fields it uses anyway. Supply
  `:forwarded-event->server-event` to leave out data that should not leave the
  browser, such as captured inputs the server does not need."
  [{:keys [query-selector bridge-bthread page-bthreads forwarded-events forwarded-event->server-event]}]
  (let [forwarded-event->server-event (or forwarded-event->server-event identity)]
    (bp/make-program!
     (into (cond-> {:dom-op (dom/make-dom-op-bthread query-selector)
                    :dom-event-redirect
                    (dom/make-dom-event-redirect-bthread)
                    :server-event-received
                    (make-server-event-received-bthread)}
             (seq forwarded-events)
             (assoc :forward-events
                    (make-forward-events-bthread forwarded-events
                                                 forwarded-event->server-event))
             bridge-bthread
             (assoc :browser-websocket-bridge bridge-bthread))
           page-bthreads)
     {:subscribers {:log log-server-messages}})))

(defn init!
  "Initialize the example browser runtime.

  Builds the app program, delegates websocket lifecycle/bridge wiring to
  `:make-connection`, starts that connection, attaches DOM events, and returns
  the program, submit, transport, and cleanup handles. `:cleanup!` closes the
  connection and removes the DOM listeners. `:submit-event!` and
  `:attach-dom-events!` are injectable host seams. Codec and
  lifecycle defaults remain with the connection manager."
  [{:keys [make-program make-connection root query-selector ws-path
           page-bthreads forwarded-events forwarded-event->server-event
           submit-event! attach-dom-events!]
    :as opts
    :or {root js/document
         query-selector #(.querySelectorAll js/document %)
         make-connection websocket-connection/make-browser-websocket-connection!
         submit-event! bp/submit-event!
         attach-dom-events! dom/attach-dom-events!}}]
  (let [!program (atom nil)
        submit! #(when-let [program @!program]
                   (submit-event! program %))
        connection (make-connection (with-supplied-manager-options
                                     {:ws-path ws-path
                                      :submit! submit!}
                                     opts))
        program (make-program {:query-selector query-selector
                               :submit! submit!
                               :transport (:transport connection)
                               :bridge-bthread (:bridge-bthread connection)
                               :page-bthreads page-bthreads
                               :forwarded-events forwarded-events
                               :forwarded-event->server-event forwarded-event->server-event})
        _ (reset! !program program)
        _ (when-let [start! (:start! connection)]
            (start!))
        detach-dom-events! (attach-dom-events! {:root root
                                                :submit! submit!})]
    {:program program
     :submit! submit!
     :transport (:transport connection)
     :cleanup! (fn []
                 (detach-dom-events!)
                 ((:cleanup! connection)))}))
