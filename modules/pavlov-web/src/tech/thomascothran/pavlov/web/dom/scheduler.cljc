(ns tech.thomascothran.pavlov.web.dom.scheduler
  "Debounce and throttle DOM events.

  Each element and event name with a running timer has a bucket:

  - `:token` identifies the timer.
  - `:waiting` is the latest event that was held back, if there is one."
  (:require [tech.thomascothran.pavlov.web.dom.interop :as interop]))

(def ^:private value-event-names
  "Events that report the latest value of a control. When these are throttled, the
  last one still has to arrive. Others, such as clicks, are actions: sending a
  second click late would turn a double click into two clicks."
  #{"input" "change"})

(defn- debounce-key
  [attr-prefix event-name]
  (keyword (str attr-prefix "-" event-name "-debounce-ms")))

(defn- throttle-key
  [attr-prefix event-name]
  (keyword (str attr-prefix "-" event-name "-throttle-ms")))

(defn- parse-ms
  "The delay in `context` under `attr-key`, or nil if there is none or it is not
  a number of milliseconds."
  [context attr-key]
  (when-let [value (get context attr-key)]
    #?(:clj (parse-long value)
       :cljs (let [ms (js/parseInt value 10)]
               (if (<= 0 ms)
                 ms
                 (do
                   (.warn js/console
                          (str "[pavlov.web.dom] ignored " (name attr-key) "="
                               (pr-str value) ": not a number of milliseconds"))
                   nil))))))

(defn- make-bucket-store
  []
  #?(:cljs (js/Map.)
     :clj (atom {})))

(defn- bucket-value
  [store element event-name]
  #?(:cljs (when-let [event->value (.get store element)]
             (.get event->value event-name))
     :clj (get @store [element event-name])))

(defn- all-buckets
  "Return `[element event-name bucket]` for every bucket."
  [store]
  #?(:cljs (vec (for [element-entry (interop/collection-seq (.entries store))
                      event-entry (interop/collection-seq (.entries (aget element-entry 1)))]
                  [(aget element-entry 0) (aget event-entry 0) (aget event-entry 1)]))
     :clj (mapv (fn [[[element event-name] bucket]] [element event-name bucket])
                @store)))

(defn- put-bucket!
  [store element event-name value]
  #?(:cljs (let [event->value (or (.get store element) (js/Map.))]
             (.set event->value event-name value)
             (.set store element event->value))
     :clj (swap! store assoc [element event-name] value))
  value)

(defn- remove-bucket!
  [store element event-name]
  #?(:cljs (when-let [event->value (.get store element)]
             (.delete event->value event-name)
             (when (zero? (.-size event->value))
               (.delete store element)))
     :clj (swap! store dissoc [element event-name])))

(defn- submit-translated!
  [params]
  ((get params :submit!)
   ((get params :translator)
    (get params :native-event)
    (get params :context))))

(defn- shaping-ms
  [attr-prefix context]
  (let [event-name (get context :dom/event-name)
        debounce-ms (parse-ms context (debounce-key attr-prefix event-name))
        throttle-ms (parse-ms context (throttle-key attr-prefix event-name))]
    (when (and debounce-ms throttle-ms)
      (throw (ex-info "Debounce and throttle cannot both be set for one event"
                      {:event-name event-name
                       :debounce-ms debounce-ms
                       :throttle-ms throttle-ms})))
    {:debounce-ms debounce-ms
     :throttle-ms throttle-ms}))

(defn- default-set-timeout!
  []
  #?(:cljs js/setTimeout
     :clj (fn [_ _]
            (throw (ex-info "set-timeout! unavailable on clj"
                            {:fn `make-event-scheduler})))))

(defn- default-clear-timeout!
  []
  #?(:cljs js/clearTimeout
     :clj (fn [_]
            (throw (ex-info "clear-timeout! unavailable on clj"
                            {:fn `make-event-scheduler})))))

(defn- start-timer!
  "Call `(on-end bucket)` after `delay-ms`, unless the bucket has a newer timer by
  then. Return the timer's token."
  [{:keys [store set-timeout!]} element event-name delay-ms on-end]
  (let [!token (volatile! nil)
        token (set-timeout!
               (fn []
                 (when-let [bucket (bucket-value store element event-name)]
                   (when (= (get bucket :token) @!token)
                     (on-end bucket))))
               delay-ms)]
    (vreset! !token token)
    token))

(defn- hold-back
  "Make `params` the event that waits in `bucket`."
  [{:keys [!held-count]} bucket params]
  (assoc bucket :waiting (assoc params :order (swap! !held-count inc))))

(defn- schedule-debounce!
  [{:keys [store clear-timeout!] :as scheduler} element event-name delay-ms params]
  (let [previous-token (get (bucket-value store element event-name) :token)
        token (start-timer! scheduler element event-name delay-ms
                            (fn [bucket]
                              (remove-bucket! store element event-name)
                              (when-let [waiting (get bucket :waiting)]
                                (submit-translated! waiting))))]
    (when previous-token
      (clear-timeout! previous-token))
    (put-bucket! store element event-name
                 (hold-back scheduler {:token token} params))))

(defn- start-throttle-interval!
  [{:keys [store] :as scheduler} element event-name delay-ms]
  (let [on-end (fn [bucket]
                 (if-let [waiting (get bucket :waiting)]
                   (do (start-throttle-interval! scheduler element event-name delay-ms)
                       (submit-translated! waiting))
                   (remove-bucket! store element event-name)))
        token (start-timer! scheduler element event-name delay-ms on-end)]
    (put-bucket! store element event-name {:token token})))

(defn- schedule-throttle!
  [{:keys [store] :as scheduler} element event-name delay-ms params]
  (if-let [bucket (bucket-value store element event-name)]
    (when (contains? value-event-names event-name)
      (put-bucket! store element event-name (hold-back scheduler bucket params)))
    (do (start-throttle-interval! scheduler element event-name delay-ms)
        (submit-translated! params))))

(defn- in-form?
  [form params]
  #?(:cljs (when-let [target (some-> (get params :native-event) .-target)]
             (or (identical? form (.-form target))
                 (.contains form target)))
     :clj false))

(defn- submit-waiting-in-form!
  "Submit the events waiting in `form`, in the order they occurred. Their timers
  keep running, but have nothing left to send."
  [{:keys [store]} form]
  (let [waiting (->> (all-buckets store)
                     (filter (fn [[_ _ bucket]]
                               (some->> (get bucket :waiting) (in-form? form))))
                     (sort-by (fn [[_ _ bucket]]
                                (get-in bucket [:waiting :order])))
                     vec)]
    (doseq [[element event-name bucket] waiting]
      (put-bucket! store element event-name (dissoc bucket :waiting))
      (submit-translated! (get bucket :waiting)))))

(defn- cancel-all!
  "Stop every timer, and drop the events that are waiting."
  [{:keys [store clear-timeout!]}]
  (doseq [[element event-name bucket] (all-buckets store)]
    (clear-timeout! (get bucket :token))
    (remove-bucket! store element event-name)))

(defn make-event-scheduler
  "Return `{:schedule! ... :cancel! ...}`.

  `:cancel!` stops every timer and drops the events that are waiting.

  `:schedule!` submits a translated DOM event now or later, depending on the
  matched element's `<prefix>-<event>-debounce-ms` and
  `<prefix>-<event>-throttle-ms` attributes.

  - Debounce sends the latest event once no other has come for that long.
  - Throttle sends the first event at once and then at most one per interval. For
    `input` and `change` it sends the latest one held back when the interval ends.
    Other events held back are dropped.
  - Events waiting in a form are sent just before the form's `submit`."
  [opts]
  (let [scheduler {:store (make-bucket-store)
                   :!held-count (atom 0)
                   :set-timeout! (or (get opts :set-timeout!)
                                     (default-set-timeout!))
                   :clear-timeout! (or (get opts :clear-timeout!)
                                       (default-clear-timeout!))}
        attr-prefix (get opts :attr-prefix "pavlov")]
    {:cancel! (fn [] (cancel-all! scheduler))
     :schedule!
     (fn [params]
       (let [context (get params :context)
             event-name (get context :dom/event-name)
             element (get context :matched-el)
             shaping (shaping-ms attr-prefix context)
             debounce-ms (get shaping :debounce-ms)
             throttle-ms (get shaping :throttle-ms)]
         (when (= "submit" event-name)
           (submit-waiting-in-form! scheduler (.-target (get params :native-event))))
         (cond
           debounce-ms
           (schedule-debounce! scheduler element event-name debounce-ms params)

           throttle-ms
           (schedule-throttle! scheduler element event-name throttle-ms params)

           :else
           (submit-translated! params))))}))
