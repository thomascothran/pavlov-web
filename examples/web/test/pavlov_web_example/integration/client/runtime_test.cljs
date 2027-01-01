(ns pavlov-web-example.integration.client.runtime-test
  (:require [cljs.test :refer [async deftest is]]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.web.server :as server]
            [pavlov-web-example.client.runtime :as runtime]
            ["jsdom" :refer [JSDOM]]))

(defn- after-ticks
  [n f]
  (if (zero? n)
    (f)
    (js/setTimeout #(after-ticks (dec n) f) 0)))

(defn- with-runtime-dom
  [f]
  (let [dom (JSDOM. (str "<main>"
                         "  <button id=\"send\" pavlov-on-click=\":runtime-test/send\" type=\"button\">Send</button>"
                         "</main>")
                    #js {:url "http://localhost/runtime-test"})
        window (.-window dom)
        document (.-document window)]
    (set! js/global.window window)
    (set! js/global.document document)
    (f document window)))

(defn- init-runtime!
  [document opts]
  (runtime/init! (merge {:root document
                         :ws-path "/ws"
                         :make-program runtime/make-bridged-program!
                         :forwarded-events #{:runtime-test/send}}
                        opts)))

(deftest cleanup-closes-the-connection-and-stops-dom-events
  (with-runtime-dom
    (fn [document _window]
      (let [!submitted (atom [])
            !closed (atom 0)
            {:keys [cleanup!]}
            (init-runtime! document
                           {:make-connection (fn [_opts]
                                               {:cleanup! #(swap! !closed inc)})
                            :submit-event! (fn [_program event]
                                             (swap! !submitted conj (:type event)))})
            click! #(.click (.querySelector document "#send"))]
        (click!)
        (cleanup!)
        (click!)
        (is (= 1 @!closed))
        (is (= [:dom/click] @!submitted))))))

(deftest init-delegates-websocket-lifecycle-to-connection-manager
  (with-runtime-dom
    (fn [document _window]
      (let [!manager-opts (atom nil)
            !program-opts (atom nil)
            !calls (atom [])
            managed-transport {:transport/id ::managed-transport}
            managed-bridge-bthread [:managed-bridge-bthread]
            make-connection (fn [opts]
                              (reset! !manager-opts opts)
                              {:transport managed-transport
                               :bridge-bthread managed-bridge-bthread
                               :start! (fn []
                                         (swap! !calls conj :start))
                               :cleanup! (fn []
                                           (swap! !calls conj :cleanup))})
            encode (fn [event]
                     [:encoded event])
            decode (fn [payload]
                     [:decoded payload])
            set-timeout! (fn [_f _delay-ms]
                           :timeout-id)
            clear-timeout! (fn [_timeout-id]
                             nil)
            set-interval! (fn [_f _interval-ms]
                            :interval-id)
            clear-interval! (fn [_interval-id]
                              nil)
            add-pagehide-listener! (fn [_f]
                                     :remove-pagehide-listener!)
            make-program (fn [opts]
                           (reset! !program-opts opts)
                           (swap! !calls conj :program)
                           {:program/id ::program})
            lifecycle (init-runtime! document {:make-connection make-connection
                                               :make-program make-program
                                               :ws-path "/runtime-ws"
                                               :encode encode
                                               :decode decode
                                               :reconnect-delays-ms [10 20]
                                               :set-timeout! set-timeout!
                                               :clear-timeout! clear-timeout!
                                               :heartbeat-interval-ms 1000
                                               :set-interval! set-interval!
                                               :clear-interval! clear-interval!
                                               :add-pagehide-listener! add-pagehide-listener!})]
        (is (some? @!manager-opts)
            "init! should ask the connection manager for websocket lifecycle wiring")
        (is (= {:ws-path "/runtime-ws"
                :encode encode
                :decode decode
                :reconnect-delays-ms [10 20]
                :set-timeout! set-timeout!
                :clear-timeout! clear-timeout!
                :heartbeat-interval-ms 1000
                :set-interval! set-interval!
                :clear-interval! clear-interval!
                :add-pagehide-listener! add-pagehide-listener!}
               (select-keys @!manager-opts [:ws-path
                                            :encode
                                            :decode
                                            :reconnect-delays-ms
                                            :set-timeout!
                                            :clear-timeout!
                                            :heartbeat-interval-ms
                                            :set-interval!
                                            :clear-interval!
                                            :add-pagehide-listener!]))
            "runtime should forward websocket lifecycle options and host seams to the connection manager")
        (is (not (contains? @!manager-opts :make-transport))
            "runtime should let the connection manager own the default browser transport factory")
        (is (fn? (:submit! @!manager-opts))
            "runtime should provide the manager a submit! callback into the program")
        (is (= managed-transport (:transport @!program-opts))
            "runtime should pass the manager transport into make-program")
        (is (= managed-bridge-bthread (:bridge-bthread @!program-opts))
            "runtime should install the manager bridge bthread in make-program")
        (when-let [cleanup! (:cleanup! lifecycle)]
          (cleanup!))
        (is (= [:program :start :cleanup]
               @!calls)
            "runtime should create the program, then start the manager, and cleanup through the manager")))))

(defn- console-lines
  "Call `f`, and return what it printed with console.log."
  [f]
  (let [!lines (atom [])
        original-log (.-log js/console)]
    (set! (.-log js/console) (fn [& args]
                               (swap! !lines conj (apply str args))))
    (try
      (f)
      (finally
        (set! (.-log js/console) original-log)))
    @!lines))

(deftest log-server-messages-prints-types-but-not-contents
  (let [log-lines (fn [event]
                    (console-lines #(runtime/log-server-messages event nil)))
        sent (log-lines {:type :pavlov.web.server/send-event
                         :event {:type :login/submitted
                                 :password "secret"}})
        received (log-lines {:type :pavlov.web.server/event-received
                             :event {:type :login/accepted
                                     :token "secret"}})]
    (is (= 1 (count sent) (count received)))
    (is (re-find #"login/submitted" (first sent)))
    (is (re-find #"login/accepted" (first received)))
    (is (not-any? #(re-find #"secret" %) (into sent received)))
    (is (= [] (log-lines {:type :dom/click})))))

(deftest make-bridged-program-logs-messages-through-a-subscriber
  (async done
         (with-runtime-dom
           (fn [_document _window]
             (let [!lines (atom [])
                   original-log (.-log js/console)
                   program (runtime/make-bridged-program!
                            {:query-selector (fn [_selector]
                                               #js [])
                             :forwarded-events #{:runtime-test/send}})]
               (set! (.-log js/console) (fn [& args]
                                          (swap! !lines conj (apply str args))))
               (bp/submit-event! program {:type :runtime-test/send
                                          :password "secret"})
               (after-ticks 8
                            (fn []
                              (set! (.-log js/console) original-log)
                              (is (= 1 (count @!lines)))
                              (is (re-find #"runtime-test/send" (str (first @!lines))))
                              (is (not-any? #(re-find #"secret" %) @!lines))
                              (bp/stop! program)
                              (done))))))))

(deftest make-bridged-program-forwards-whole-events-by-default
  (async done
         (with-runtime-dom
           (fn [_document _window]
             (let [!events (atom [])
                   event {:type :runtime-test/send
                          :pavlov-item-id "42"}
                   program (runtime/make-bridged-program!
                            {:query-selector (fn [_selector]
                                               #js [])
                             :forwarded-events #{:runtime-test/send}})]
               (bp/subscribe! program
                              ::capture
                              (fn [selected-event _]
                                (swap! !events conj selected-event)))
               (bp/submit-event! program event)
               (after-ticks 8
                            (fn []
                              (is (= [event {:type :pavlov.web.server/send-event
                                             :event event}]
                                     (mapv #(dissoc % :on-error-event-type) @!events)))
                              (bp/stop! program)
                              (done))))))))

(deftest make-bridged-program-sends-unsent-events-in-order-after-reconnecting
  (async done
         (with-runtime-dom
           (fn [_document _window]
             (let [!sent (atom [])
                   connected {:type :pavlov.web.server/connected}
                   disconnected {:type :pavlov.web.server/disconnected}
                   click (fn [id] {:type :runtime-test/send :id id})
                   program (runtime/make-bridged-program!
                            {:query-selector (fn [_selector]
                                               #js [])
                             :bridge-bthread (server/make-server-bridge-bthread
                                              nil
                                              {:send! #(swap! !sent conj (:id %))
                                               :encode identity})
                             :forwarded-events #{:runtime-test/send}})]
               (doseq [event [(click 1) connected (click 2)
                              disconnected (click 3) (click 4) (click 5)]]
                 (bp/submit-event! program event))
               (after-ticks 8
                            (fn []
                              (is (= [1 2] @!sent)
                                  "a click before the first connection should be sent once connected")
                              (bp/submit-event! program connected)
                              (bp/submit-event! program (click 6))
                              (after-ticks 8
                                           (fn []
                                             (is (= [1 2 3 4 5 6] @!sent))
                                             (bp/stop! program)
                                             (done))))))))))

(deftest make-bridged-program-does-not-retry-events-that-cannot-be-encoded
  (async done
         (with-runtime-dom
           (fn [_document _window]
             (let [!sent (atom [])
                   !attempts (atom [])
                   !errors (atom [])
                   original-error (.-error js/console)
                   connected {:type :pavlov.web.server/connected}
                   click (fn [id] {:type :runtime-test/send :id id})
                   program (runtime/make-bridged-program!
                            {:query-selector (fn [_selector]
                                               #js [])
                             :bridge-bthread (server/make-server-bridge-bthread
                                              nil
                                              {:send! #(swap! !sent conj (:id %))
                                               :encode (fn [event]
                                                         (swap! !attempts conj (:id event))
                                                         (when (= 1 (:id event))
                                                           (throw (js/Error. "cannot encode")))
                                                         event)})
                             :forwarded-events #{:runtime-test/send}})]
               (set! (.-error js/console) (fn [& args]
                                            (swap! !errors conj (apply str args))))
               (doseq [event [connected (click 1) (click 2) connected (click 3)]]
                 (bp/submit-event! program event))
               (after-ticks 8
                            (fn []
                              (set! (.-error js/console) original-error)
                              (is (= [2 3] @!sent)
                                  "it should not hold up later events")
                              (is (= [1 2 3] @!attempts))
                              (is (= 1 (count @!errors)))
                              (bp/stop! program)
                              (done))))))))

(deftest make-bridged-program-composes-dom-page-bthreads-and-forwards-configured-events
  (async done
         (with-runtime-dom
           (fn [_document _window]
             (let [!events (atom [])
                   page-bthread (b/step
                                 (fn [_state event]
                                   [nil (cond-> {:wait-on #{:runtime-test/page-input}}
                                          (= :runtime-test/page-input (:type event))
                                          (assoc :request #{{:type :runtime-test/page-output
                                                             :source (:source event)}}))]))
                   program (runtime/make-bridged-program!
                            {:query-selector (fn [_selector]
                                               #js [])
                             :submit! (fn [_event] nil)
                             :page-bthreads {:page page-bthread}
                             :forwarded-events #{:runtime-test/send}
                             :forwarded-event->server-event (fn [event]
                                                              {:type (:type event)
                                                               :id (:id event)})})]
               (bp/subscribe! program
                              ::capture
                              (fn [selected-event _]
                                (swap! !events conj selected-event)))
               (bp/submit-event! program {:type :dom/click
                                          :pavlov-on-click :runtime-test/send
                                          :id 42})
               (bp/submit-event! program {:type :runtime-test/page-input
                                          :source :page})
               (after-ticks 8
                            (fn []
                              (is (some #(= :runtime-test/send (:type %))
                                        @!events)
                                  "DOM redirect bthread should turn configured DOM events into app events")
                              (is (some #(= {:type :pavlov.web.server/send-event
                                             :event {:type :runtime-test/send
                                                     :id 42}}
                                           (select-keys % [:type :event]))
                                        @!events)
                                  "forwarded app events should request a server send event")
                              (is (some #(= {:type :runtime-test/page-output
                                             :source :page}
                                           (select-keys % [:type :source]))
                                        @!events)
                                  "runtime programs should include supplied page bthreads")
                              (bp/stop! program)
                              (done))))))))
