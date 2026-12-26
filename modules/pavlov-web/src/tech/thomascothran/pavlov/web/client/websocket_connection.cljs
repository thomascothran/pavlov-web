(ns tech.thomascothran.pavlov.web.client.websocket-connection
  (:require [tech.thomascothran.pavlov.web.server :as server]
            [tech.thomascothran.pavlov.web.server.websocket :as websocket]))

(defn- websocket-url
  [ws-path]
  (if (exists? js/window)
    (let [location (.-location js/window)
          protocol (if (= "https:" (.-protocol location))
                     "wss:"
                     "ws:")]
      (str protocol "//" (.-host location) ws-path))
    ws-path))

(defn- make-default-browser-transport
  [opts]
  (when (fn? js/WebSocket)
    (websocket/make-browser-websocket-transport opts)))

(defn- add-window-listener!
  [event-name handler]
  (when (and (exists? js/window)
             (.-addEventListener js/window))
    (.addEventListener js/window event-name handler)))

(defn- clear-timer!
  [!timer-id clear!]
  (when-let [timer-id @!timer-id]
    (clear! timer-id)
    (reset! !timer-id nil)))

(defn- make-heartbeat-manager!
  "Creates heartbeat controls for a single browser websocket connection.

  The manager starts heartbeat sends only after the transport reports a connected
  lifecycle event. A dropped network does not close the socket, so if nothing has
  arrived by the end of an interval that began with a heartbeat, the manager
  closes the transport, which reports the disconnection.

  Heartbeats are reserved bridge payloads and are intentionally contained here so
  browser liveness policy stays outside the shared bridge and raw websocket
  transport."
  [{:keys [encode heartbeat-interval-ms set-interval! clear-interval!]}
   !transport]
  (let [!interval-id (atom nil)
        !heard? (atom false)
        clear! (fn []
                 (clear-timer! !interval-id clear-interval!))
        send-heartbeat! (fn [transport]
                          (try
                            (let [encode! (or (:encode transport) encode identity)]
                              ((:send! transport)
                               (encode! {:type server/heartbeat-type})))
                            (catch :default _ nil)))]
    {:clear! clear!
     :heard! (fn [] (reset! !heard? true))
     :start! (fn []
               (when (and heartbeat-interval-ms
                          (nil? @!interval-id))
                 ;; Opening the connection counts as hearing from the server.
                 (reset! !heard? true)
                 (reset! !interval-id
                         (set-interval!
                          (fn []
                            (let [transport @!transport]
                              (if @!heard?
                                (do (reset! !heard? false)
                                    (send-heartbeat! transport))
                                ((:close! transport)))))
                          heartbeat-interval-ms))))}))

(defn- reconnect-delay-ms
  "Between half and all of the configured delay, so that the clients of a server
  that restarts do not all come back at the same moment."
  [reconnect-delays-ms random attempt]
  (let [delay-ms (or (nth reconnect-delays-ms attempt nil)
                     (last reconnect-delays-ms))]
    (js/Math.round (* delay-ms (+ 0.5 (* 0.5 (random)))))))

(defn- make-reconnect-manager!
  "Creates reconnect controls for transport lifecycle events.

  Reconnect policy is driven by browser-client lifecycle events, not by the
  transport or bridge. Duplicate timers are prevented, attempts are reset after a
  successful connection, and no reconnect work happens unless `active?` returns
  true."
  [{:keys [reconnect-delays-ms random set-timeout! clear-timeout!]}
   !transport
   active?]
  (let [!timer-id (atom nil)
        !attempt (atom 0)
        clear! (fn []
                 (reset! !attempt 0)
                 (clear-timer! !timer-id clear-timeout!))]
    {:clear! clear!
     :connected! clear!
     :disconnected! (fn []
                      (when (and (active?)
                                 (nil? @!timer-id))
                        (let [attempt @!attempt
                              delay-ms (reconnect-delay-ms reconnect-delays-ms random attempt)]
                          (swap! !attempt inc)
                          (reset! !timer-id
                                  (set-timeout!
                                   (fn []
                                     (reset! !timer-id nil)
                                     (when (active?)
                                       ((:connect! @!transport))))
                                   delay-ms)))))}))

(defn- submit-with-lifecycle!
  [submit! heartbeat reconnect event]
  (submit! event)
  (case (:type event)
    :pavlov.web.server/connected
    (do
      ((:connected! reconnect))
      ((:start! heartbeat)))

    :pavlov.web.server/disconnected
    (do
      ((:clear! heartbeat))
      ((:disconnected! reconnect)))

    nil))

(defn make-browser-websocket-connection!
  "Create reusable browser websocket bridge wiring and lifecycle controls.

  This browser-client manager centralizes host orchestration that every
  websocket-backed browser runtime would otherwise need to duplicate: delayed
  reconnects, heartbeat liveness, cleanup, and page suspension. Keeping those
  responsibilities here lets app runtimes compose pages and bthreads while the
  shared bridge remains transport-agnostic and the websocket transport remains
  focused on socket mechanics.

  Required config, one of:
  - `:ws-path` is the websocket path, resolved against `js/window.location` when
    available.
  - `:url` is a full websocket URL, such as `wss://api.example.com/ws`, for a
    server on another host. That server must accept connections from this page's
    origin.

  Optional seams:
  - `:submit!` receives transport lifecycle/domain events before manager policy
    reacts; defaults to an inert function.
  - `:make-transport`, `:encode`, and `:decode` configure the underlying browser
    websocket transport. An omitted or nil codec leaves the transport's own
    default in place, which passes payloads through unchanged.
  - `:reconnect-delays-ms` configures the waits between attempts to reconnect. Each
    wait is a random time between half and all of the configured one. `:random`
    returns a number from 0 to 1, and defaults to `js/Math.random`.
  - `:heartbeat-interval-ms` turns on detection of dead connections; it is off by
    default. The browser sends a heartbeat each interval. If nothing arrives from
    the server before the next one is due, it disconnects and reconnects. The
    server must answer heartbeats, as `make-ring-websocket-adapter` does;
    otherwise a quiet connection is taken for a dead one.
  - timer, `:add-pagehide-listener!`, and `:add-pageshow-listener!` functions are
    injectable for deterministic runtimes and tests.

  The connection closes when the page is hidden (`pagehide`) and reconnects if the
  browser restores that page, for example with the Back button (`pageshow`).

  Returns `{:transport ... :bridge-bthread ... :start! ... :cleanup! ...}`.
  Construction does not connect; call `:start!` to connect once, and call
  `:cleanup!` to close the transport and cancel reconnect/heartbeat work.

  Example:
  ```clojure
  (let [{:keys [bridge-bthread start! cleanup!]}
        (make-browser-websocket-connection!
          {:ws-path \"/ws\"
           :submit! submit-to-program!
           :encode encode-event
           :decode decode-event
           :heartbeat-interval-ms 30000})]
    ;; install bridge-bthread in the browser program, then:
    (start!)
    cleanup!)
  ```"
  [{:keys [ws-path url random submit! make-transport encode decode reconnect-delays-ms heartbeat-interval-ms set-timeout! clear-timeout! set-interval! clear-interval! add-pagehide-listener! add-pageshow-listener!]
    :or {submit! (fn [_] nil)
         make-transport make-default-browser-transport
         reconnect-delays-ms [250 1000 5000 10000]
         set-timeout! js/setTimeout
         clear-timeout! js/clearTimeout
         set-interval! js/setInterval
         clear-interval! js/clearInterval
         add-pagehide-listener! #(add-window-listener! "pagehide" %)
         add-pageshow-listener! #(add-window-listener! "pageshow" %)}}]
  (let [!transport (atom nil)
        !cleaned? (atom false)
        !suspended? (atom false)
        !started? (atom false)
        heartbeat (make-heartbeat-manager! {:encode encode
                                            :heartbeat-interval-ms heartbeat-interval-ms
                                            :set-interval! set-interval!
                                            :clear-interval! clear-interval!}
                                           !transport)
        reconnect (make-reconnect-manager! {:reconnect-delays-ms reconnect-delays-ms
                                            :random (or random #(js/Math.random))
                                            :set-timeout! set-timeout!
                                            :clear-timeout! clear-timeout!}
                                           !transport
                                           (fn []
                                             (not (or @!cleaned? @!suspended?))))
        disconnect! (fn []
                      ((:clear! reconnect))
                      ((:clear! heartbeat))
                      (when-let [transport @!transport]
                        ((:close! transport))))
        cleanup! (fn []
                   (when (compare-and-set! !cleaned? false true)
                     (disconnect!)))
        ;; A browser can keep a hidden page in memory and restore it as it was,
        ;; so hiding must not end the connection for good.
        suspend! (fn [& _]
                   (when (and (not @!cleaned?)
                              (compare-and-set! !suspended? false true))
                     (disconnect!)))
        resume! (fn [& _]
                  (when (and (compare-and-set! !suspended? true false)
                             (not @!cleaned?)
                             @!started?)
                    (when-let [transport @!transport]
                      ((:connect! transport)))))
        managed-submit! (fn [event]
                          (submit-with-lifecycle! submit! heartbeat reconnect event))
        transport (make-transport (cond-> {:url (or url (websocket-url ws-path))
                                           :ws-path ws-path
                                           :submit! managed-submit!
                                           :submit-event! managed-submit!
                                           :on-message! (:heard! heartbeat)}
                                    encode (assoc :encode encode)
                                    decode (assoc :decode decode)))]
    (reset! !transport transport)
    (add-pagehide-listener! suspend!)
    (add-pageshow-listener! resume!)
    {:transport transport
     :bridge-bthread (when transport
                       (server/make-server-bridge-bthread submit! transport))
     :start! (fn []
               (when (and (not @!cleaned?)
                          transport
                          (compare-and-set! !started? false true)
                          (not @!suspended?))
                 ((:connect! transport))))
     :cleanup! cleanup!}))
