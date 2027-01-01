(ns tech.thomascothran.pavlov.web.unit.client.websocket-connection-test
  (:require [cljs.test :refer [deftest is]]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.web.client.websocket-connection :as connection]
            [tech.thomascothran.pavlov.web.server :as server]
            [tech.thomascothran.pavlov.web.server.websocket :as websocket]))

(deftest make-browser-websocket-connection-returns-lifecycle-controls-with-explicit-idempotent-start
  (let [!connect-calls (atom 0)
        fake-transport {:connect! (fn []
                                    (swap! !connect-calls inc)
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn [] nil)
                        :encode identity
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [_event] nil)
                    :make-transport (fn [_opts]
                                      fake-transport)})]
    (is (map? lifecycle)
        "constructing a browser websocket connection should return lifecycle wiring")
    (is (identical? fake-transport (:transport lifecycle))
        "the lifecycle map should expose the constructed transport")
    (is (contains? lifecycle :bridge-bthread)
        "the lifecycle map should expose bridge bthread wiring for the runtime")
    (is (fn? (:start! lifecycle))
        "the lifecycle map should expose an explicit start! function")
    (is (fn? (:cleanup! lifecycle))
        "the lifecycle map should expose a cleanup! function")
    (is (= 0 @!connect-calls)
        "construction should not connect the browser transport")
    (when (fn? (:start! lifecycle))
      ((:start! lifecycle))
      ((:start! lifecycle)))
    (is (= 1 @!connect-calls)
        "start! should connect once and repeated start! calls should not duplicate the connection start")))

(defn- check-payloads-are-edn!
  "Send and receive through the real transport, faking only the socket."
  [codec-opts]
  (let [!sent-payloads (atom [])
        !submitted-events (atom [])
        socket #js {:readyState 1
                    :send (fn [payload]
                            (swap! !sent-payloads conj payload))
                    :close (fn [] nil)}
        {:keys [bridge-bthread start! cleanup!]}
        (connection/make-browser-websocket-connection!
         (merge {:ws-path "/ws"
                 :random (constantly 1)
                 :submit! (fn [event]
                            (swap! !submitted-events conj event))
                 :make-transport (fn [opts]
                                   (websocket/make-browser-websocket-transport
                                    (assoc opts :websocket-factory
                                           (fn [& _args] socket))))}
                codec-opts))]
    (start!)
    (.onopen socket)
    (b/notify! bridge-bthread nil)
    (b/notify! bridge-bthread {:type :pavlov.web.server/connected})
    (b/notify! bridge-bthread {:type :pavlov.web.server/send-event
                               :event {:values {:email "a"}}})
    (is (= ["{:values {:email \"a\"}}"] @!sent-payloads))

    (.onmessage socket #js {:data "{:type :task/created :tags #{\"a\"}}"})
    (is (= [{:type :pavlov.web.server/connected}
            {:type :pavlov.web.server/event-received
             :event {:type :task/created :tags #{"a"}}}]
           @!submitted-events))
    (cleanup!)))

(deftest omitted-codec-uses-the-transport-defaults
  (check-payloads-are-edn! {}))

(deftest nil-codec-uses-the-transport-defaults
  (check-payloads-are-edn! {:encode nil :decode nil}))

(deftest cleanup-before-explicit-start-makes-later-start-terminal
  (let [!connect-calls (atom 0)
        fake-transport {:connect! (fn []
                                    (swap! !connect-calls inc)
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn [] nil)
                        :encode identity
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [_event] nil)
                    :make-transport (fn [_opts]
                                      fake-transport)})]
    (is (fn? (:cleanup! lifecycle))
        "the lifecycle map should expose cleanup! before callers explicitly start")
    (is (fn? (:start! lifecycle))
        "the lifecycle map should expose start! for explicit connection starts")

    ((:cleanup! lifecycle))
    ((:start! lifecycle))

    (is (= 0 @!connect-calls)
        "cleanup! before explicit start should be terminal, so a later start! must not connect the transport")))

(deftest disconnected-event-schedules-one-reconnect-timeout-that-connects-transport
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !timeouts (atom [])
        !cleared-timeouts (atom [])
        !connect-calls (atom 0)
        fake-transport {:connect! (fn []
                                    (swap! !connect-calls inc)
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn [] nil)
                        :encode identity
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [event]
                               (swap! !submitted-events conj event))
                    :make-transport (fn [opts]
                                      (reset! !transport-opts opts)
                                      fake-transport)
                    :reconnect-delays-ms [123]
                    :set-timeout! (fn [callback delay-ms]
                                    (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                      (swap! !timeouts conj {:id timer-id
                                                             :callback callback
                                                             :delay-ms delay-ms})
                                      timer-id))
                    :clear-timeout! (fn [timer-id]
                                      (swap! !cleared-timeouts conj timer-id))})
        disconnected-event {:type :pavlov.web.server/disconnected}]
    (is (identical? fake-transport (:transport lifecycle))
        "the public API should still expose the manager-created transport")
    (is (fn? (:submit! @!transport-opts))
        "the manager should give the transport a submit function so transport lifecycle events are observable")

    ((:submit! @!transport-opts) disconnected-event)

    (is (= [disconnected-event] @!submitted-events)
        "transport lifecycle events should still be forwarded to the caller submit function")
    (is (= [123] (mapv :delay-ms @!timeouts))
        "a disconnected lifecycle event should schedule reconnect using the configured delay")

    ((:submit! @!transport-opts) disconnected-event)

    (is (= 1 (count @!timeouts))
        "additional disconnected events should not schedule duplicate reconnect timers while one is pending")
    (is (= 0 @!connect-calls)
        "scheduling reconnect should not connect until the timer callback fires")
    (is (fn? (:callback (first @!timeouts)))
        "the scheduled reconnect timer should capture a callback")

    (when-let [callback (:callback (first @!timeouts))]
      (callback))

    (is (= 1 @!connect-calls)
        "firing the reconnect timer callback should reconnect the manager-created transport")
    (is (empty? @!cleared-timeouts)
        "duplicate prevention should not require clearing the pending reconnect timer")))

(deftest disconnected-event-from-submit-event-seam-schedules-one-reconnect-timeout-that-connects-transport
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !timeouts (atom [])
        !cleared-timeouts (atom [])
        !connect-calls (atom 0)
        fake-transport {:connect! (fn []
                                    (swap! !connect-calls inc)
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn [] nil)
                        :encode identity
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [event]
                               (swap! !submitted-events conj event))
                    :make-transport (fn [opts]
                                      (reset! !transport-opts opts)
                                      fake-transport)
                    :reconnect-delays-ms [123]
                    :set-timeout! (fn [callback delay-ms]
                                    (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                      (swap! !timeouts conj {:id timer-id
                                                             :callback callback
                                                             :delay-ms delay-ms})
                                      timer-id))
                    :clear-timeout! (fn [timer-id]
                                      (swap! !cleared-timeouts conj timer-id))})
        disconnected-event {:type :pavlov.web.server/disconnected}]
    (is (identical? fake-transport (:transport lifecycle))
        "the public API should still expose the manager-created transport")
    (is (fn? (:submit-event! @!transport-opts))
        "the manager should give the browser transport a submit-event! function for real lifecycle events")

    ((:submit-event! @!transport-opts) disconnected-event)

    (is (= [disconnected-event] @!submitted-events)
        "transport lifecycle events from the real submit-event! seam should be forwarded to the caller submit function")
    (is (= [123] (mapv :delay-ms @!timeouts))
        "a disconnected lifecycle event from the real submit-event! seam should schedule reconnect using the configured delay")

    ((:submit-event! @!transport-opts) disconnected-event)

    (is (= 1 (count @!timeouts))
        "additional submit-event! disconnected events should not schedule duplicate reconnect timers while one is pending")
    (is (= 0 @!connect-calls)
        "scheduling reconnect from submit-event! should not connect until the timer callback fires")
    (is (fn? (:callback (first @!timeouts)))
        "the scheduled reconnect timer should capture a callback")

    (when-let [callback (:callback (first @!timeouts))]
      (callback))

    (is (= 1 @!connect-calls)
        "firing the submit-event!-scheduled reconnect timer callback should reconnect the manager-created transport")
    (is (empty? @!cleared-timeouts)
        "duplicate prevention should not require clearing the pending reconnect timer")))

(deftest connected-event-from-submit-event-seam-clears-pending-reconnect-and-resets-delay
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !timeouts (atom [])
        !cleared-timeouts (atom [])
        fake-transport {:connect! (fn []
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn [] nil)
                        :encode identity
                        :decode identity}
        _lifecycle (connection/make-browser-websocket-connection!
                    {:ws-path "/ws"
                     :random (constantly 1)
                     :submit! (fn [event]
                                (swap! !submitted-events conj event))
                     :make-transport (fn [opts]
                                       (reset! !transport-opts opts)
                                       fake-transport)
                     :reconnect-delays-ms [123 456]
                     :set-timeout! (fn [callback delay-ms]
                                     (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                       (swap! !timeouts conj {:id timer-id
                                                              :callback callback
                                                              :delay-ms delay-ms})
                                       timer-id))
                     :clear-timeout! (fn [timer-id]
                                       (swap! !cleared-timeouts conj timer-id))})
        disconnected-event {:type :pavlov.web.server/disconnected}
        connected-event {:type :pavlov.web.server/connected}]
    (is (fn? (:submit-event! @!transport-opts))
        "the manager should receive real browser transport lifecycle events through submit-event!")

    ((:submit-event! @!transport-opts) disconnected-event)
    (is (= [{:id "timer-1"
             :delay-ms 123}]
           (mapv #(select-keys % [:id :delay-ms]) @!timeouts))
        "a disconnected event should create one pending reconnect using the first configured delay")

    ((:submit-event! @!transport-opts) connected-event)
    (is (= [disconnected-event connected-event] @!submitted-events)
        "a connected transport lifecycle event should still be forwarded to the caller submit function")
    (is (= ["timer-1"] @!cleared-timeouts)
        "a connected event should clear the pending reconnect timeout")

    ((:submit-event! @!transport-opts) disconnected-event)
    (is (= [{:id "timer-1"
              :delay-ms 123}
             {:id "timer-2"
              :delay-ms 123}]
            (mapv #(select-keys % [:id :delay-ms]) @!timeouts))
         "after connected resets reconnect state, a later disconnected event should schedule a fresh reconnect with the first delay")))

(deftest failed-reconnect-attempts-advance-delay-cap-and-connected-resets-retry-state
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !timeouts (atom [])
        !connect-calls (atom 0)
        fake-transport {:connect! (fn []
                                    (swap! !connect-calls inc)
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn [] nil)
                        :encode identity
                        :decode identity}
        _lifecycle (connection/make-browser-websocket-connection!
                    {:ws-path "/ws"
                     :random (constantly 1)
                     :submit! (fn [event]
                                (swap! !submitted-events conj event))
                     :make-transport (fn [opts]
                                       (reset! !transport-opts opts)
                                       fake-transport)
                     :reconnect-delays-ms [100 200 300]
                     :set-timeout! (fn [callback delay-ms]
                                     (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                       (swap! !timeouts conj {:id timer-id
                                                              :callback callback
                                                              :delay-ms delay-ms})
                                       timer-id))
                     :clear-timeout! (fn [_timer-id] nil)})
        disconnected-event {:type :pavlov.web.server/disconnected}
        connected-event {:type :pavlov.web.server/connected}
        submit-event! (:submit-event! @!transport-opts)]
    (is (fn? submit-event!)
        "reconnect retry state should be driven by the real browser transport submit-event! seam")

    (submit-event! disconnected-event)
    (is (= [100] (mapv :delay-ms @!timeouts))
        "the first disconnect should use the first configured reconnect delay")

    ((:callback (nth @!timeouts 0)))
    (submit-event! disconnected-event)
    (is (= [100 200] (mapv :delay-ms @!timeouts))
        "a failed reconnect attempt should advance to the second configured reconnect delay")

    ((:callback (nth @!timeouts 1)))
    (submit-event! disconnected-event)
    (is (= [100 200 300] (mapv :delay-ms @!timeouts))
        "subsequent failed reconnect attempts should continue through configured delays")

    ((:callback (nth @!timeouts 2)))
    (submit-event! disconnected-event)
    (is (= [100 200 300 300] (mapv :delay-ms @!timeouts))
        "failed reconnect attempts should cap at the final configured delay")

    ((:callback (nth @!timeouts 3)))
    (submit-event! connected-event)
    (submit-event! disconnected-event)

    (is (= [100 200 300 300 100] (mapv :delay-ms @!timeouts))
        "a connected lifecycle event should reset retry state so the next disconnect uses the first delay")
    (is (= 4 @!connect-calls)
        "each fired reconnect timer should invoke transport reconnect exactly once")
    (is (= [disconnected-event disconnected-event disconnected-event disconnected-event connected-event disconnected-event]
           @!submitted-events)
        "all transport lifecycle events should still be forwarded to the caller submit function")))

(deftest send-path-loss-through-manager-bridge-schedules-reconnect-without-replaying-domain-event
  (let [domain-event {:type :task.command/create
                      :request/id #uuid "11111111-1111-1111-1111-111111111111"
                      :task/name "Take out trash"}
        encoded-payload {:wire/event domain-event}
        disconnected-event {:type :pavlov.web.server/disconnected}
        !transport-opts (atom nil)
        !submitted-events (atom [])
        !timeouts (atom [])
        !connect-calls (atom 0)
        !sent-payloads (atom [])
        fake-transport {:connect! (fn []
                                    (swap! !connect-calls inc)
                                    :connected-socket)
                        :send! (fn [payload]
                                  (swap! !sent-payloads conj payload)
                                  ((:submit-event! @!transport-opts) disconnected-event)
                                  (throw (js/Error. "socket send failed")))
                        :close! (fn [] nil)
                        :encode (fn [event]
                                  {:wire/event event})
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [event]
                               (swap! !submitted-events conj event))
                    :make-transport (fn [opts]
                                      (reset! !transport-opts opts)
                                      fake-transport)
                    :reconnect-delays-ms [123]
                    :set-timeout! (fn [callback delay-ms]
                                    (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                      (swap! !timeouts conj {:id timer-id
                                                             :callback callback
                                                             :delay-ms delay-ms})
                                      timer-id))
                    :clear-timeout! (fn [_timer-id] nil)})
        bridge-bthread (:bridge-bthread lifecycle)]
    (is (fn? (:submit-event! @!transport-opts))
        "send-path loss should be observable through the real transport submit-event! seam")
    (is (some? bridge-bthread)
        "the manager should expose the bridge bthread used by callers to send domain events")

    (b/notify! bridge-bthread nil)
    (b/notify! bridge-bthread {:type :pavlov.web.server/connected})
    (b/notify! bridge-bthread {:type :pavlov.web.server/send-event
                               :event domain-event})

    (is (= [encoded-payload] @!sent-payloads)
        "the bridge should encode and send the original domain event exactly once before loss is detected")
    (is (= [disconnected-event] @!submitted-events)
        "the transport-submitted disconnected event should be forwarded to the caller")
    (is (= [{:id "timer-1"
             :delay-ms 123}]
           (mapv #(select-keys % [:id :delay-ms]) @!timeouts))
        "send-path loss should schedule one reconnect timer")
    (is (= 0 @!connect-calls)
        "the reconnect should wait for the scheduled timer")

    (when-let [callback (:callback (first @!timeouts))]
      (callback))

    (is (= 1 @!connect-calls)
        "the reconnect timer should reconnect the manager-created transport")
    (is (= [encoded-payload] @!sent-payloads)
        "the original domain event should not be resent automatically after reconnect")))

(deftest heartbeat-lifecycle-starts-after-connected-sends-through-transport-and-stops-on-loss-or-cleanup
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !sent-payloads (atom [])
        !intervals (atom [])
        !cleared-intervals (atom [])
        fake-transport {:connect! (fn []
                                    :connected-socket)
                        :send! (fn [payload]
                                  (swap! !sent-payloads conj payload))
                        :close! (fn [] nil)
                        :encode (fn [event]
                                  [:encoded event])
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [event]
                               (swap! !submitted-events conj event))
                    :make-transport (fn [opts]
                                      (reset! !transport-opts opts)
                                      fake-transport)
                    :heartbeat-interval-ms 4242
                    :set-interval! (fn [callback interval-ms]
                                     (let [interval-id (str "interval-" (inc (count @!intervals)))]
                                       (swap! !intervals conj {:id interval-id
                                                               :callback callback
                                                               :interval-ms interval-ms})
                                       interval-id))
                    :clear-interval! (fn [interval-id]
                                       (swap! !cleared-intervals conj interval-id))})
        connected-event {:type :pavlov.web.server/connected}
        disconnected-event {:type :pavlov.web.server/disconnected}
        heartbeat-event {:type server/heartbeat-type}]
    (is (fn? (:submit-event! @!transport-opts))
        "heartbeat behavior should be driven by the real browser transport submit-event! seam")
    (is (empty? @!intervals)
        "construction alone should not start heartbeat scheduling")

    ((:submit-event! @!transport-opts) connected-event)

    (is (= [connected-event] @!submitted-events)
        "the connected lifecycle event should still be forwarded to the caller submit function")
    (is (= [{:id "interval-1"
             :interval-ms 4242}]
           (mapv #(select-keys % [:id :interval-ms]) @!intervals))
        "a transport-submitted connected event should start heartbeat scheduling with the configured interval")
    (is (fn? (:callback (first @!intervals)))
        "the scheduled heartbeat interval should capture a callback")

    (when-let [callback (:callback (first @!intervals))]
      (callback))

    (is (= [[:encoded heartbeat-event]] @!sent-payloads)
        "the heartbeat callback should send the encoded reserved heartbeat event through the manager-created transport")

    ((:submit-event! @!transport-opts) disconnected-event)
    (is (= ["interval-1"] @!cleared-intervals)
        "a disconnected lifecycle event should clear the active heartbeat interval")

    ((:submit-event! @!transport-opts) connected-event)
    (is (= [{:id "interval-1"
             :interval-ms 4242}
            {:id "interval-2"
             :interval-ms 4242}]
           (mapv #(select-keys % [:id :interval-ms]) @!intervals))
        "a later connected event should start a fresh heartbeat interval")

    ((:cleanup! lifecycle))
    (is (= ["interval-1" "interval-2"] @!cleared-intervals)
        "cleanup should clear the active heartbeat interval")))

(deftest heartbeat-send-failures-are-contained-below-app-semantics
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !intervals (atom [])
        fake-transport {:connect! (fn []
                                    :connected-socket)
                        :send! (fn [_payload]
                                  (throw (js/Error. "heartbeat send failed")))
                        :close! (fn [] nil)
                        :encode (fn [event]
                                  [:encoded event])
                        :decode identity}
        _lifecycle (connection/make-browser-websocket-connection!
                    {:ws-path "/ws"
                     :random (constantly 1)
                     :submit! (fn [event]
                                (swap! !submitted-events conj event))
                     :make-transport (fn [opts]
                                       (reset! !transport-opts opts)
                                       fake-transport)
                     :heartbeat-interval-ms 4242
                     :set-interval! (fn [callback interval-ms]
                                      (let [interval-id (str "interval-" (inc (count @!intervals)))]
                                        (swap! !intervals conj {:id interval-id
                                                                :callback callback
                                                                :interval-ms interval-ms})
                                        interval-id))
                     :clear-interval! (fn [_interval-id] nil)})
        connected-event {:type :pavlov.web.server/connected}]
    (is (fn? (:submit-event! @!transport-opts))
        "heartbeat behavior should be driven by the real browser transport submit-event! seam")

    ((:submit-event! @!transport-opts) connected-event)

    (is (= [{:id "interval-1"
             :interval-ms 4242}]
           (mapv #(select-keys % [:id :interval-ms]) @!intervals))
        "a connected lifecycle event should start deterministic heartbeat scheduling")

    (is (= :no-throw
           (try
             ((:callback (first @!intervals)))
             :no-throw
             (catch js/Error _error
               :threw)))
        "heartbeat transport send failures should be contained inside the timer callback")
    (is (= [connected-event] @!submitted-events)
        "heartbeat transport failures should not emit app/domain events to the caller submit function")))

(deftest cleanup-and-pagehide-teardown-close-transport-clear-reconnect-and-stop-future-reconnects
  (let [!transport-opts (atom nil)
        !submitted-events (atom [])
        !timeouts (atom [])
        !cleared-timeouts (atom [])
        !close-calls (atom 0)
        !pagehide-handler (atom nil)
        fake-transport {:connect! (fn []
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn []
                                  (swap! !close-calls inc))
                        :encode identity
                        :decode identity}
        lifecycle (connection/make-browser-websocket-connection!
                   {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [event]
                               (swap! !submitted-events conj event))
                    :make-transport (fn [opts]
                                      (reset! !transport-opts opts)
                                      fake-transport)
                    :reconnect-delays-ms [123]
                    :set-timeout! (fn [callback delay-ms]
                                    (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                      (swap! !timeouts conj {:id timer-id
                                                             :callback callback
                                                             :delay-ms delay-ms})
                                      timer-id))
                    :clear-timeout! (fn [timer-id]
                                      (swap! !cleared-timeouts conj timer-id))
                    :add-pagehide-listener! (fn [handler]
                                              (reset! !pagehide-handler handler))})
        disconnected-event {:type :pavlov.web.server/disconnected}]
    (is (fn? (:submit-event! @!transport-opts))
        "cleanup behavior is driven by the real browser transport submit-event! seam")
    (is (fn? @!pagehide-handler)
        "the manager should register a pagehide handler")

    ((:submit-event! @!transport-opts) disconnected-event)
    (is (= [{:id "timer-1"
             :delay-ms 123}]
           (mapv #(select-keys % [:id :delay-ms]) @!timeouts))
        "a disconnected event should create one pending reconnect before cleanup")

    ((:cleanup! lifecycle))
    (is (= 1 @!close-calls)
        "cleanup! should close the manager-created browser transport")
    (is (= ["timer-1"] @!cleared-timeouts)
        "cleanup! should clear the pending reconnect timeout")

    ((:cleanup! lifecycle))
    (is (= 1 @!close-calls)
        "cleanup! should be idempotent and not close the transport twice")
    (is (= ["timer-1"] @!cleared-timeouts)
        "cleanup! should be idempotent and not clear the same timeout twice")

    ((:submit-event! @!transport-opts) disconnected-event)
    (is (= 1 (count @!timeouts))
        "after cleanup, later disconnected events should not schedule reconnect")

    (when (fn? @!pagehide-handler)
      (@!pagehide-handler))
    (is (= 1 @!close-calls)
        "pagehide after cleanup should do nothing"))

  (let [!pagehide-handler (atom nil)
        !close-calls (atom 0)
        fake-transport {:connect! (fn []
                                    :connected-socket)
                        :send! (fn [_payload] nil)
                        :close! (fn []
                                  (swap! !close-calls inc))
                        :encode identity
                        :decode identity}
        _lifecycle (connection/make-browser-websocket-connection!
                    {:ws-path "/ws"
                     :random (constantly 1)
                     :submit! (fn [_event] nil)
                     :make-transport (fn [_opts]
                                       fake-transport)
                     :set-timeout! (fn [_callback _delay-ms]
                                     :timer)
                     :clear-timeout! (fn [_timer-id] nil)
                     :add-pagehide-listener! (fn [handler]
                                               (reset! !pagehide-handler handler))})]
    (is (fn? @!pagehide-handler)
        "the injected pagehide seam should receive a teardown handler")
    (when (fn? @!pagehide-handler)
      (@!pagehide-handler)
      (@!pagehide-handler))
    (is (= 1 @!close-calls)
        "repeated pagehide events should close the transport once")))

(defn- make-fake-socket []
  (let [socket #js {:readyState 0 :closeCalls 0}]
    (set! (.-send socket) (fn [_payload] nil))
    (set! (.-close socket) (fn []
                             (set! (.-closeCalls socket) (inc (.-closeCalls socket)))
                             (set! (.-readyState socket) 2)))
    socket))

(defn- open-socket! [socket]
  (set! (.-readyState socket) 1)
  (.onopen socket))

(defn- lose-socket!
  "Browsers report a failed or dropped connection as an error, then a close."
  [socket]
  (set! (.-readyState socket) 3)
  (.onerror socket #js {})
  (.onclose socket #js {:code 1006 :reason "" :wasClean false}))

(defn- make-connection-with-fake-sockets!
  "The real manager over the real transport, with only sockets and timers faked."
  [opts]
  (let [!sockets (atom [])
        !timeouts (atom [])
        !cleared-timeouts (atom [])
        !submitted-events (atom [])]
    (merge {:!sockets !sockets
            :!timeouts !timeouts
            :!cleared-timeouts !cleared-timeouts
            :!submitted-events !submitted-events}
           (connection/make-browser-websocket-connection!
            (merge {:ws-path "/ws"
                    :random (constantly 1)
                    :submit! (fn [event]
                               (swap! !submitted-events conj event))
                    :encode identity
                    :decode identity
                    :make-transport (fn [transport-opts]
                                      (websocket/make-browser-websocket-transport
                                       (assoc transport-opts :websocket-factory
                                              (fn [& _args]
                                                (let [socket (make-fake-socket)]
                                                  (swap! !sockets conj socket)
                                                  socket)))))
                    :set-timeout! (fn [callback delay-ms]
                                    (let [timer-id (str "timer-" (inc (count @!timeouts)))]
                                      (swap! !timeouts conj {:id timer-id
                                                             :callback callback
                                                             :delay-ms delay-ms})
                                      timer-id))
                    :clear-timeout! (fn [timer-id]
                                      (swap! !cleared-timeouts conj timer-id))}
                   opts)))))

(deftest sockets-that-never-open-keep-scheduling-reconnects
  (let [{:keys [start! !sockets !timeouts !submitted-events]}
        (make-connection-with-fake-sockets! {})]
    (start!)
    (dotimes [_ 5]
      (lose-socket! (last @!sockets))
      (when-let [reconnect! (:callback (last @!timeouts))]
        (reconnect!)))
    (is (= [250 1000 5000 10000 10000]
           (mapv :delay-ms @!timeouts))
        "each failed attempt should schedule the next one")
    (is (= 6 (count @!sockets)))
    (is (= (repeat 5 {:type :pavlov.web.server/disconnected})
           @!submitted-events)
        "a failed attempt should report disconnected once, not once per callback")

    (open-socket! (last @!sockets))
    (lose-socket! (last @!sockets))
    (is (= 250 (:delay-ms (last @!timeouts)))
        "a successful connection should start the delays again")))

(defn- make-heartbeat-connection!
  "Also return `:end-interval!`, which ends the newest heartbeat interval unless
  it was cleared, and `:!sent`, the payloads sent by every socket."
  []
  (let [!intervals (atom [])
        !cleared (atom #{})
        !sent (atom [])
        connection (make-connection-with-fake-sockets!
                    {:heartbeat-interval-ms 10
                     :set-interval! (fn [callback _interval-ms]
                                      (swap! !intervals conj callback)
                                      (count @!intervals))
                     :clear-interval! #(swap! !cleared conj %)})]
    (assoc connection
           :!sent !sent
           :end-interval! (fn []
                            (when-not (contains? @!cleared (count @!intervals))
                              ((last @!intervals))))
           :open! (fn []
                    (let [socket (last @(:!sockets connection))]
                      (set! (.-send socket) #(swap! !sent conj %))
                      (open-socket! socket))))))

(def heartbeat-event {:type server/heartbeat-type})

(deftest a-silent-heartbeat-interval-disconnects-and-reconnects
  (let [{:keys [start! open! end-interval! !sockets !timeouts !submitted-events !sent]}
        (make-heartbeat-connection!)]
    (start!)
    (open!)
    (end-interval!)
    (is (= [heartbeat-event] @!sent))
    (is (= [{:type :pavlov.web.server/connected}] @!submitted-events)
        "the server has had no heartbeat to answer yet")

    (end-interval!)
    (is (= [heartbeat-event] @!sent))
    (is (= 1 (.-closeCalls (first @!sockets))))
    (is (= [{:type :pavlov.web.server/connected}
            {:type :pavlov.web.server/disconnected}]
           @!submitted-events))
    (is (= [250] (mapv :delay-ms @!timeouts)))
    (end-interval!)
    (is (= 1 (count @!timeouts))
        "heartbeats stop until the next connection")

    ((:callback (last @!timeouts)))
    (open!)
    (end-interval!)
    (is (= [heartbeat-event heartbeat-event] @!sent)
        "the new connection starts afresh")
    (is (= :pavlov.web.server/connected (:type (last @!submitted-events))))))

(deftest any-message-from-the-server-keeps-the-connection
  (let [{:keys [start! open! end-interval! !sockets !submitted-events !sent]}
        (make-heartbeat-connection!)]
    (start!)
    (open!)
    (end-interval!)
    (.onmessage (first @!sockets) #js {:data heartbeat-event})
    (end-interval!)
    (.onmessage (first @!sockets) #js {:data {:type :task/created}})
    (end-interval!)
    (is (= 3 (count @!sent)))
    (is (= [{:type :pavlov.web.server/connected}
            {:type :pavlov.web.server/event-received
             :event {:type :task/created}}]
           @!submitted-events)
        "heartbeats are not reported to the program")
    (end-interval!)
    (is (= :pavlov.web.server/disconnected (:type (last @!submitted-events)))
        "one message counts for one interval only")))

(defn- first-reconnect-delay-ms
  [random]
  (let [{:keys [start! !sockets !timeouts]}
        (make-connection-with-fake-sockets! {:random random
                                             :reconnect-delays-ms [1000]})]
    (start!)
    (lose-socket! (first @!sockets))
    (:delay-ms (first @!timeouts))))

(deftest reconnect-delays-vary-between-half-and-all-of-the-configured-delay
  (is (= 500 (first-reconnect-delay-ms (constantly 0))))
  (is (= 750 (first-reconnect-delay-ms (constantly 0.5)))))

(deftest reconnect-delays-are-random-by-default
  (is (< 1 (count (set (repeatedly 20 #(first-reconnect-delay-ms nil)))))))

(deftest a-full-url-replaces-the-address-of-the-page
  (let [!url (atom nil)
        make-transport (fn [opts]
                         (reset! !url (:url opts))
                         {:connect! (fn []) :send! (fn [_]) :close! (fn [])})]
    (connection/make-browser-websocket-connection!
     {:url "wss://api.example.test/ws" :make-transport make-transport})
    (is (= "wss://api.example.test/ws" @!url))))

(defn- make-page-connection! []
  (let [!hide (atom nil)
        !show (atom nil)]
    (assoc (make-connection-with-fake-sockets!
            {:add-pagehide-listener! #(reset! !hide %)
             :add-pageshow-listener! #(reset! !show %)})
           :hide-page! (fn [] (when-let [handler @!hide] (handler)))
           :show-page! (fn [] (when-let [handler @!show] (handler))))))

(deftest page-restored-from-the-back-forward-cache-reconnects
  (let [{:keys [start! hide-page! show-page! !sockets !timeouts !submitted-events]}
        (make-page-connection!)]
    (start!)
    (show-page!)
    (is (= 1 (count @!sockets))
        "the pageshow of an ordinary page load should not open another socket")

    (open-socket! (first @!sockets))
    (hide-page!)
    (is (= 1 (.-closeCalls (first @!sockets))))
    (is (empty? @!timeouts)
        "a hidden page should not schedule reconnects")

    (show-page!)
    (is (= 2 (count @!sockets)))
    (open-socket! (last @!sockets))
    (is (= [{:type :pavlov.web.server/connected}
            {:type :pavlov.web.server/disconnected}
            {:type :pavlov.web.server/connected}]
           @!submitted-events))

    (lose-socket! (last @!sockets))
    (is (= [250] (mapv :delay-ms @!timeouts))
        "a restored page should reconnect after later outages")))

(deftest hiding-the-page-cancels-a-pending-reconnect
  (let [{:keys [start! hide-page! show-page! !sockets !timeouts !cleared-timeouts]}
        (make-page-connection!)]
    (start!)
    (lose-socket! (first @!sockets))
    (hide-page!)
    (is (= (mapv :id @!timeouts) @!cleared-timeouts))
    (show-page!)
    (is (= 2 (count @!sockets))
        "restoring the page should connect at once instead of waiting")))

(deftest restoring-the-page-does-not-undo-cleanup-or-start-the-connection
  (let [{:keys [start! cleanup! hide-page! show-page! !sockets]}
        (make-page-connection!)]
    (hide-page!)
    (show-page!)
    (is (= 0 (count @!sockets))
        "only start! should make the first connection")
    (start!)
    (hide-page!)
    (cleanup!)
    (show-page!)
    (is (= 1 (count @!sockets))
        "cleanup! should be permanent")))
