(ns tech.thomascothran.pavlov.web.integration.dom.scheduler-test
  (:require [cljs.test :refer [deftest is]]
            [tech.thomascothran.pavlov.web.dom.scheduler :as scheduler]))

(defn- make-fake-timeouts
  []
  (let [!scheduled (atom [])
        !cleared (atom [])
        !next-id (atom 0)
        set-timeout! (fn [f ms]
                       (let [token (keyword (str "timer-" (swap! !next-id inc)))]
                         (swap! !scheduled conj {:token token
                                                 :f f
                                                 :ms ms})
                         token))
        clear-timeout! (fn [token]
                         (swap! !cleared conj token))]
    {:!scheduled !scheduled
     :!cleared !cleared
     :set-timeout! set-timeout!
     :clear-timeout! clear-timeout!}))

(defn- make-schedule-fn
  [set-timeout! clear-timeout!]
  (:schedule! (scheduler/make-event-scheduler {:set-timeout! set-timeout!
                                               :clear-timeout! clear-timeout!})))

(deftest make-event-scheduler-debounces-opted-in-events-via-injected-set-timeout
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        !translated (atom [])
        !submitted (atom [])
        native-event #js {:value "Buy milk"}
        matched-el #js {}
        context {:dom/event-name "input"
                 :matched-el matched-el
                 :pavlov-on-input :task-form/input-changed
                 :pavlov-input-debounce-ms "10"}
        event-scheduler! (make-schedule-fn set-timeout! clear-timeout!)
        translator (fn [event resolved-context]
                     (swap! !translated conj [event resolved-context])
                     {:type :dom/input
                      :dom/input {:value (.-value event)}})
        submit! (fn [event]
                  (swap! !submitted conj event))]
    (event-scheduler! {:native-event native-event
                       :context context
                       :translator translator
                       :submit! submit!})
    (is (= [] @!translated))
    (is (= [] @!submitted))
    (is (= [{:token :timer-1
             :f (:f (first @!scheduled))
             :ms 10}]
           @!scheduled))
    (is (fn? (:f (first @!scheduled))))
    (is (= [] @!cleared))))

(deftest make-event-scheduler-cancels-the-prior-debounce-timer-and-submits-the-latest-event-when-invoked
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        !translated (atom [])
        !submitted (atom [])
        matched-el #js {}
        context {:dom/event-name "input"
                 :matched-el matched-el
                 :pavlov-on-input :task-form/input-changed
                 :pavlov-input-debounce-ms "10"}
        first-event #js {:value "Buy"}
        second-event #js {:value "Buy milk"}
        event-scheduler! (make-schedule-fn set-timeout! clear-timeout!)
        translator (fn [event resolved-context]
                     (swap! !translated conj [event resolved-context])
                     {:type :dom/input
                      :dom/input {:value (.-value event)}})
        submit! (fn [event]
                  (swap! !submitted conj event))]
    (event-scheduler! {:native-event first-event
                       :context context
                       :translator translator
                       :submit! submit!})
    (event-scheduler! {:native-event second-event
                       :context context
                       :translator translator
                       :submit! submit!})
    (is (= [:timer-1]
           @!cleared))
    (is (= 2
           (count @!scheduled)))
    ((:f (second @!scheduled)))
    (is (= [[second-event context]]
           @!translated))
    (is (= [{:type :dom/input
             :dom/input {:value "Buy milk"}}]
           @!submitted))))

(deftest a-delay-that-is-not-a-number-is-ignored-with-a-warning
  (let [{:keys [!scheduled set-timeout! clear-timeout!]} (make-fake-timeouts)
        schedule! (make-schedule-fn set-timeout! clear-timeout!)
        !submitted (atom [])
        !warnings (atom [])
        original-warn (.-warn js/console)]
    (set! (.-warn js/console) #(swap! !warnings conj %))
    (try
      (doseq [bad ["abc" "" "-5"]
              shaping ["debounce" "throttle"]]
        (schedule! {:native-event #js {}
                    :context {:dom/event-name "input"
                              :matched-el #js {}
                              (keyword (str "pavlov-input-" shaping "-ms")) bad}
                    :translator (fn [_ _] :input)
                    :submit! #(swap! !submitted conj %)}))
      (finally
        (set! (.-warn js/console) original-warn)))
    (is (= [] @!scheduled))
    (is (= (repeat 6 :input) @!submitted))
    (is (= 6 (count @!warnings)))
    (is (re-find #"pavlov-input-debounce-ms.*abc" (str (first @!warnings))))))

(defn- throttled-events
  "Return `:send!`, which schedules an event with a value, `:end-interval!`,
  which fires the newest timer, and the submitted values."
  [event-name]
  (let [{:keys [!scheduled set-timeout! clear-timeout!]} (make-fake-timeouts)
        !values (atom [])
        element #js {}
        schedule! (make-schedule-fn set-timeout! clear-timeout!)]
    {:!scheduled !scheduled
     :!values !values
     :end-interval! (fn [] ((:f (last @!scheduled))))
     :send! (fn [value]
              (schedule! {:native-event #js {:value value}
                          :context {:dom/event-name event-name
                                    :matched-el element
                                    (keyword (str "pavlov-" event-name "-throttle-ms")) "10"}
                          :translator (fn [native-event _context]
                                        {:value (.-value native-event)})
                          :submit! #(swap! !values conj (:value %))}))}))

(deftest throttled-input-sends-the-first-value-then-the-latest
  (let [{:keys [!scheduled !values send! end-interval!]} (throttled-events "input")]
    (run! send! ["c" "ca" "cat"])
    (is (= ["c"] @!values))
    (is (= [10] (mapv :ms @!scheduled)))
    (end-interval!)
    (is (= ["c" "cat"] @!values))
    (is (= [10 10] (mapv :ms @!scheduled))
        "the latest value starts an interval of its own")
    (send! "cats")
    (is (= ["c" "cat"] @!values))
    (end-interval!)
    (is (= ["c" "cat" "cats"] @!values))
    (end-interval!)
    (is (= ["c" "cat" "cats"] @!values))
    (send! "dog")
    (is (= ["c" "cat" "cats" "dog"] @!values)
        "an interval with nothing held back ends the throttling")))

(deftest a-single-throttled-event-is-sent-once
  (let [{:keys [!scheduled !values send! end-interval!]} (throttled-events "input")]
    (send! "c")
    (end-interval!)
    (is (= ["c"] @!values))
    (is (= 1 (count @!scheduled)))))

(deftest repeated-throttled-actions-are-dropped
  ;; A second click is a repeated action, not a newer value. Sending it late
  ;; would turn a double click into two clicks.
  (let [{:keys [!values send! end-interval!]} (throttled-events "click")]
    (run! send! ["first" "second"])
    (end-interval!)
    (is (= ["first"] @!values))))

(deftest throttle-buckets-distinguish-different-dom-elements
  (let [{:keys [!scheduled set-timeout! clear-timeout!]} (make-fake-timeouts)
        !submitted (atom [])
        first-element #js {}
        second-element #js {}
        schedule! (make-schedule-fn set-timeout! clear-timeout!)
        translator (fn [native-event _context]
                     {:type :dom/input :value (.-value native-event)})
        submit! #(swap! !submitted conj %)
        params (fn [element value]
                 {:native-event #js {:value value}
                  :context {:dom/event-name "input"
                            :matched-el element
                            :pavlov-input-throttle-ms "10"}
                  :translator translator
                  :submit! submit!})]
    (schedule! (params first-element "first"))
    (schedule! (params second-element "second"))
    (is (= 2 (count @!scheduled)))
    (is (= [{:type :dom/input :value "first"}
            {:type :dom/input :value "second"}]
           @!submitted))))

(deftest throttle-buckets-distinguish-different-events-on-the-same-element
  (let [{:keys [!scheduled set-timeout! clear-timeout!]} (make-fake-timeouts)
        !submitted (atom [])
        element #js {}
        schedule! (make-schedule-fn set-timeout! clear-timeout!)
        translator (fn [_native-event context]
                     {:type (keyword "dom" (:dom/event-name context))})
        submit! #(swap! !submitted conj %)]
    (schedule! {:native-event #js {}
                :context {:dom/event-name "input"
                          :matched-el element
                          :pavlov-input-throttle-ms "10"}
                :translator translator
                :submit! submit!})
    (schedule! {:native-event #js {}
                :context {:dom/event-name "click"
                          :matched-el element
                          :pavlov-click-throttle-ms "10"}
                :translator translator
                :submit! submit!})
    (is (= 2 (count @!scheduled)))
    (is (= [{:type :dom/input}
            {:type :dom/click}]
           @!submitted))))

(deftest replacing-one-elements-debounce-does-not-clear-another-elements-timer
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        !submitted (atom [])
        first-element #js {}
        second-element #js {}
        schedule! (make-schedule-fn set-timeout! clear-timeout!)
        translator (fn [native-event _context]
                     {:type :dom/input :value (.-value native-event)})
        submit! #(swap! !submitted conj %)
        params (fn [element value]
                 {:native-event #js {:value value}
                  :context {:dom/event-name "input"
                            :matched-el element
                            :pavlov-input-debounce-ms "10"}
                  :translator translator
                  :submit! submit!})]
    (schedule! (params first-element "first-old"))
    (schedule! (params second-element "second"))
    (schedule! (params first-element "first-latest"))
    (is (= [:timer-1] @!cleared))
    ((:f (second @!scheduled)))
    ((:f (nth @!scheduled 2)))
    (is (= [{:type :dom/input :value "second"}
            {:type :dom/input :value "first-latest"}]
           @!submitted))))
