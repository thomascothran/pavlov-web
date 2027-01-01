(ns tech.thomascothran.pavlov.web.integration.server-test
  (:require [cljs.test :refer [async deftest is]]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.web.server :as server]))

(deftest server-namespace-loads
  (is true))

(deftest make-server-bridge-bthread-does-not-block-send-events-before-connecting
  (let [bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:connect! (fn [& _] nil)
                  :send! (fn [& _] nil)
                  :close! (fn [& _] nil)
                  :encode identity
                  :decode identity})]
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread nil)))))

(deftest make-server-bridge-bthread-encodes-and-sends-semantic-event-after-connected-using-current-websocket
  (let [!calls (atom [])
        !websocket (atom nil)
        websocket-handle {:websocket/id "current"}
        semantic-event {:type :task.command/create
                        :request/id #uuid "11111111-1111-1111-1111-111111111111"
                        :task/name "Take out trash"}
        encoded-payload {:wire/event semantic-event}
        bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:connect! (fn [& _] nil)
                  :!websocket !websocket
                  :send! (fn [websocket payload]
                           (swap! !calls conj [:send! websocket payload]))
                  :close! (fn [& _] nil)
                  :encode (fn [event]
                            (swap! !calls conj [:encode event])
                            encoded-payload)
                   :decode identity})]
    (b/notify! bthread nil)
    (reset! !websocket websocket-handle)
    (b/notify! bthread {:type :pavlov.web.server/connected})
    (b/notify! bthread {:type :pavlov.web.server/send-event
                        :event semantic-event})
    (is (= [[:encode semantic-event]
            [:send! websocket-handle encoded-payload]]
           @!calls))))

(deftest make-server-bridge-bthread-does-not-block-send-events-after-disconnected
  (let [bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:connect! (fn [& _] nil)
                   :send! (fn [& _] nil)
                   :close! (fn [& _] nil)
                   :encode identity
                   :decode identity})]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.server/connected})
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread {:type :pavlov.web.server/disconnected})))))

(deftest make-server-bridge-bthread-does-not-call-connect-on-initialization
  (let [!connect-calls (atom [])
        bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:connect! (fn [callbacks]
                              (swap! !connect-calls conj callbacks)
                              :fake-connection)
                  :send! (fn [& _] nil)
                  :close! (fn [& _] nil)
                  :encode identity
                  :decode identity})]
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread nil)))
    (is (= []
           @!connect-calls))))

(deftest make-server-bridge-bthread-initializes-disconnected-when-connect-omitted
  (let [bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:send! (fn [& _] nil)
                  :close! (fn [& _] nil)
                  :encode identity
                  :decode identity})]
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread nil)))))

(deftest make-server-bridge-bthread-transitions-between-connected-and-disconnected-from-host-submitted-events
  (let [bthread (server/make-server-bridge-bthread
                 (fn [_event] nil)
                 {:send! (fn [& _] nil)
                  :close! (fn [& _] nil)
                  :encode identity
                  :decode identity})]
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (do
             (b/notify! bthread nil)
             (b/notify! bthread {:type :pavlov.web.server/connected}))))
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread {:type :pavlov.web.server/disconnected})))))

(deftest make-server-bridge-bthread-allows-host-submitted-event-received-events
  (let [decoded-event {:type :task.event/created
                       :request/id #uuid "11111111-1111-1111-1111-111111111111"
                       :task/id 123}
        bthread (server/make-server-bridge-bthread
                   (fn [_event] nil)
                   {:send! (fn [& _] nil)
                    :close! (fn [& _] nil)
                    :encode identity
                    :decode identity})]
    (b/notify! bthread nil)
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread {:type :pavlov.web.server/event-received
                               :event decoded-event})))))

(deftest make-server-bridge-bthread-requests-failure-event-when-send-throws
  (let [semantic-event {:type :task.command/create
                        :request/id #uuid "11111111-1111-1111-1111-111111111111"
                        :task/name "Take out trash"}
        bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:connect! (fn [& _] nil)
                  :send! (fn [_]
                           (throw (js/Error. "socket not writable")))
                  :close! (fn [& _] nil)
                  :encode identity
                  :decode identity})]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.server/connected})
    (let [bid (b/notify! bthread {:type :pavlov.web.server/send-event
                                  :event semantic-event
                                  :on-error-event-type :task.command/send-failed})
          requested-events (:request bid)
          error-event (first requested-events)]
      (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
             (select-keys bid [:wait-on])))
      (is (= 1 (count requested-events)))
      (is (= :task.command/send-failed
             (:type error-event)))
      (is (= semantic-event
             (:event error-event)))
      (is (= :send-error (:reason error-event)))
      (is (map? error-event))
       (is (map? (:error error-event)))
       (is (= "socket not writable"
              (get-in error-event [:error :message]))))))

(deftest make-server-bridge-bthread-requests-failure-event-when-encode-throws
  (let [semantic-event {:type :task.command/create
                        :request/id #uuid "11111111-1111-1111-1111-111111111111"
                        :task/name "Take out trash"}
        bthread (server/make-server-bridge-bthread
                 (fn [_] nil)
                 {:connect! (fn [& _] nil)
                  :send! (fn [_]
                           (throw (js/Error. "send should not run after encode failure")))
                  :close! (fn [& _] nil)
                  :encode (fn [_]
                            (throw (js/Error. "encode exploded")))
                  :decode identity})]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.server/connected})
    (let [bid (b/notify! bthread {:type :pavlov.web.server/send-event
                                  :event semantic-event
                                  :on-error-event-type :task.command/send-failed})
          requested-events (:request bid)
          error-event (first requested-events)]
      (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
             (select-keys bid [:wait-on])))
      (is (= 1 (count requested-events)))
      (is (= :task.command/send-failed
             (:type error-event)))
      (is (= semantic-event
             (:event error-event)))
      (is (= :encode-error (:reason error-event)))
      (is (map? error-event))
      (is (map? (:error error-event)))
      (is (= "encode exploded"
             (get-in error-event [:error :message]))))))

(deftest make-server-bridge-bthread-supports-fake-transport-connect-send-receive-disconnect-flow
  (let [semantic-event {:type :task.command/create
                        :request/id #uuid "11111111-1111-1111-1111-111111111111"
                        :task/name "Take out trash"}
        encoded-payload {:wire/event semantic-event}
        inbound-raw-payload {:raw/event :task-created}
        decoded-event {:type :task.event/created
                       :request/id #uuid "11111111-1111-1111-1111-111111111111"
                       :task/id 123}
        !submitted-events (atom [])
        !sent-payloads (atom [])
        !bridge (atom nil)
        decode (fn [payload]
                 (is (= inbound-raw-payload payload))
                 decoded-event)
        submit-event! (fn [event]
                        (swap! !submitted-events conj event)
                        (b/notify! @!bridge event))
        bthread (server/make-server-bridge-bthread
                   submit-event!
                   {:send! (fn [payload]
                             (swap! !sent-payloads conj payload))
                    :close! (fn [& _] nil)
                    :encode (fn [event]
                              {:wire/event event})
                    :decode decode})]
    (reset! !bridge bthread)
    (b/notify! bthread nil)
    (submit-event! {:type :pavlov.web.server/connected})
    (b/notify! bthread {:type :pavlov.web.server/send-event
                        :event semantic-event})
    (submit-event! {:type :pavlov.web.server/event-received
                    :event (decode inbound-raw-payload)})
    (submit-event! {:type :pavlov.web.server/disconnected})
    (is (= [encoded-payload]
           @!sent-payloads))
    (is (= [{:type :pavlov.web.server/connected}
            {:type :pavlov.web.server/event-received
             :event decoded-event}
            {:type :pavlov.web.server/disconnected}]
           @!submitted-events))
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread {:type :some/other-event})))))

(defn- send-task [id]
  {:type :pavlov.web.server/send-event
   :event {:type :task/create :id id}
   :on-error-event-type :task/not-sent})

(defn- select-events!
  "Run a program with a bridge, submit `events`, and pass the selected events to
  `on-selected`. `send!` receives the program and the payload."
  [send! bthreads events on-selected]
  (let [!program (atom nil)
        !selected (atom [])
        program (bp/make-program!
                 (merge {:bridge (server/make-server-bridge-bthread
                                  nil
                                  {:send! #(send! @!program %)
                                   :encode identity})}
                        bthreads)
                 {:subscribers {:record (fn [event _]
                                          (swap! !selected conj event))}})]
    (reset! !program program)
    (doseq [event events]
      (bp/submit-event! program event))
    (js/setTimeout (fn []
                     (bp/stop! program)
                     (on-selected @!selected))
                   20)))

(deftest every-send-while-disconnected-requests-its-failure-event
  (async done
         (let [!sent (atom [])]
           (select-events!
            (fn [_program payload] (swap! !sent conj payload))
            {}
            [(send-task 1)
             {:type :pavlov.web.server/connected}
             {:type :pavlov.web.server/disconnected}
             (send-task 2)
             (send-task 3)]
            (fn [selected]
              (is (= [] @!sent))
              (is (= (mapv (fn [id]
                             {:type :task/not-sent
                              :event {:type :task/create :id id}
                              :reason :disconnected})
                           [1 2 3])
                     (filterv #(= :task/not-sent (:type %)) selected)))
              (done))))))

(deftest failure-event-survives-a-disconnection-reported-by-the-failed-send
  (async done
         (select-events!
          (fn [program _payload]
            (bp/submit-event! program {:type :pavlov.web.server/disconnected})
            (throw (js/Error. "socket is not open")))
          {}
          [{:type :pavlov.web.server/connected}
           (send-task 1)]
          (fn [selected]
            (is (= 1 (count (filter #(= :pavlov.web.server/disconnected (:type %))
                                    selected))))
            (is (= [{:type :task/not-sent
                     :event {:type :task/create :id 1}
                     :reason :send-error
                     :error {:message "socket is not open"}}]
                   (filterv #(= :task/not-sent (:type %)) selected)))
            (done)))))

(deftest bridge-keeps-requesting-the-failure-event-when-the-connection-changes
  (let [bthread (server/make-server-bridge-bthread
                 nil {:send! (fn [_] nil) :encode identity})
        _ (b/notify! bthread nil)
        bid (b/notify! bthread (send-task 1))]
    (is (= #{:pavlov.web.server/send-event} (:block bid))
        "another send should not replace the failure before it is selected")
    (is (= bid (b/notify! bthread {:type :pavlov.web.server/connected})))
    (is (nil? (:request (b/notify! bthread (first (:request bid)))))
        "the failure should be requested only until it is selected")))

(deftest requesting-bthread-controls-what-follows-a-failed-send
  (async done
         (select-events!
          (fn [_program _payload] nil)
          {:task (b/bids [{:wait-on #{:task/save-clicked}}
                          {:request #{(send-task 1)}}
                          {:wait-on #{:task/not-sent}}
                          {:request #{{:type :task/show-offline-message}}}])}
          [{:type :task/save-clicked}]
          (fn [selected]
            (is (= [:task/save-clicked
                    :pavlov.web.server/send-event
                    :task/not-sent
                    :task/show-offline-message]
                   (mapv :type selected)))
            (done)))))

(deftest failed-send-without-an-error-event-type-requests-nothing
  (let [bthread (server/make-server-bridge-bthread
                 nil {:send! (fn [_] nil) :encode identity})]
    (b/notify! bthread nil)
    (is (= {:wait-on #{:pavlov.web.server/connected
                       :pavlov.web.server/disconnected
                       :pavlov.web.server/send-event}}
           (b/notify! bthread (dissoc (send-task 1) :on-error-event-type))))))
