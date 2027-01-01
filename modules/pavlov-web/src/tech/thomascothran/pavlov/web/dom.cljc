(ns tech.thomascothran.pavlov.web.dom
  (:require [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.event :as event]
            [tech.thomascothran.pavlov.web.dom.op :as dom-op]
            [tech.thomascothran.pavlov.web.dom.event-translators :as event-translators]
            [tech.thomascothran.pavlov.web.dom.interop :as interop]
            [tech.thomascothran.pavlov.web.dom.scheduler :as scheduler]))

(def built-in-default-translators
  {"click" event-translators/default-click-translator
   "change" event-translators/default-input-translator
   "focusin" event-translators/default-focus-translator
   "focusout" event-translators/default-focus-translator
   "input" event-translators/default-input-translator
   "keydown" event-translators/default-keydown-translator
   "reset" event-translators/default-reset-translator
   "submit" event-translators/default-submit-translator
   "drag"  event-translators/default-drag-translator
   "dragenter" event-translators/default-dragenter-translator
   "dragstart" event-translators/default-dragstart-translator
   "dragover" event-translators/default-dragover-translator
   "dragend" event-translators/default-dragend-translator
   "dragleave" event-translators/default-dragleave-translator
   "drop" event-translators/default-drop-translator})

(def ^:private dom-op-event-types
  #{:pavlov.web.dom/op
    :pavlov.web.dom/ops})

(defn make-dom-op-bthread
  "Apply the DOM ops in `:pavlov.web.dom/op` and `:pavlov.web.dom/ops` events.

  An op that throws does not stop the others. The bthread then requests
  `{:type :pavlov.web.dom/op-failed :failures [{:op op :error {:message ...}}]}`
  and blocks further DOM ops until that event is selected, so that a later op
  cannot replace the report. Blocking `:pavlov.web.dom/op-failed` therefore
  holds back all DOM ops after a failure.

  `query-selector` takes a CSS selector and returns the matching elements. It
  defaults to querying `js/document`."
  ([] (make-dom-op-bthread #?(:cljs #(.querySelectorAll js/document %)
                              :clj (constantly nil))))
  ([query-selector]
   ;; b/step, not b/scenario: DOM ops and the selection of its own failure report
   ;; can come in any order, and each is answered the same way, so there is no
   ;; sequence to tell.
   (b/step
    (fn [_state event]
      (let [failures (when event
                       (dom-op/-run-ops! query-selector event))]
        [nil (cond-> {:wait-on dom-op-event-types}
               (seq failures)
               (assoc :request #{{:type :pavlov.web.dom/op-failed
                                  :failures failures}}
                      :block dom-op-event-types))])))))

(defn- copied-on-key
  "Find the copied `pavlov-on-*` attribute key that corresponds to a raw
  `:dom/...` event.

  Raw DOM events are first emitted with all copied `pavlov-*` attributes from
  the matched element. The redirect bthread uses this helper to map a raw event
  like `:dom/click` to the copied configuration key such as
  `:pavlov-on-click`, so it can request the semantic event named by that
  attribute."
  [incoming-event dom-event-type]
  (let [suffix (str "-on-" (name dom-event-type))]
    (some (fn [k]
            (when (and (keyword? k)
                       (.endsWith (name k) suffix))
              k))
          (keys incoming-event))))

(defn- redirected-event
  "The semantic event that a raw DOM event's element names, or nil."
  [dom-event-types incoming-event]
  (let [dom-event-type (some-> incoming-event event/type)]
    (when (contains? dom-event-types dom-event-type)
      (when-let [semantic-type (some->> (copied-on-key incoming-event dom-event-type)
                                        (get incoming-event))]
        (assoc incoming-event :type semantic-type)))))

(defn make-dom-event-redirect-bthread
  "Request the event named by an element's `pavlov-on-<event>` attribute when the
  raw `:dom/<event>` event occurs, with the same contents.

  `event-names` are the DOM events to redirect, as strings. They default to the
  events with a built-in translator. To add others, pass the same names here and
  as `:events` to `attach-dom-events!`, which also needs a translator for each:

  ```clojure
  (def event-names (conj (:events default-dom-opts) \"pointerdown\"))

  (make-dom-event-redirect-bthread event-names)
  (attach-dom-events! {:events event-names
                       :translators {\"pointerdown\" translate-pointerdown}
                       :submit! submit!})
  ```"
  ([]
   (make-dom-event-redirect-bthread (keys built-in-default-translators)))
  ([event-names]
   (b/scenario
    ;; One step, so that it still hears DOM events while its own request is
    ;; blocked. If a click asks for a blocked `:save`, the next one must still
    ;; be able to ask for `:cancel`.
    [(fn [{:keys [event state]}]
       (let [semantic-event (redirected-event (:dom-event-types state) event)]
         {:bid (cond-> {:wait-on (:dom-event-types state)}
                 semantic-event (assoc :request #{semantic-event}))
          :next-step :current}))]
    {:initial-state
     {:dom-event-types (into #{} (map #(keyword "dom" %)) event-names)}})))

(defn- attr-name-for-event
  [attr-prefix event-name]
  (str attr-prefix "-on-" event-name))

(defn- capture-selector-attr-name
  [attr-prefix]
  (str attr-prefix "-capture-selector"))

#?(:cljs
   (defn- copied-pavlov-attrs
     [attr-prefix element]
     (reduce (fn [acc attr]
               (let [attr-name (.-name attr)]
                 (if (.startsWith attr-name (str attr-prefix "-"))
                   (assoc acc (keyword attr-name) (.-value attr))
                   acc)))
             {}
             (interop/collection-seq (.-attributes element)))))

#?(:cljs
   (defn- child-dom-value
     [element]
     (let [tag-name (some-> (.-tagName element) (.toLowerCase))
           element-type (.-type element)]
       (cond-> {}
         (#{"input" "textarea" "select"} tag-name)
         (assoc :dom/value (.-value element))

         (#{"checkbox" "radio"} element-type)
         (assoc :dom/checked? (.-checked element))))))

#?(:cljs
   (defn- child-context
     [attr-prefix element]
     (merge {:id (.-id element)
             :tag (some-> (.-tagName element) (.toLowerCase))}
            (when-let [element-type (.-type element)]
              {:type element-type})
            (child-dom-value element)
            (copied-pavlov-attrs attr-prefix element))))

#?(:cljs
   (defn- captured-elements
     [attr-prefix root-node matched-el]
     (when-let [selector (.getAttribute matched-el (capture-selector-attr-name attr-prefix))]
       (->> (.querySelectorAll root-node selector)
            interop/collection-seq
            (mapv #(child-context attr-prefix %))))))

(defn default-resolve-from-attributes
  ([native-event]
   (default-resolve-from-attributes "pavlov" native-event))
  ([attr-prefix native-event]
   #?(:cljs
      (let [event-name (.-type native-event)
            attr-name (attr-name-for-event attr-prefix event-name)
            root (.-currentTarget native-event)
            target (.-target native-event)
            matched-el (when (and target (.-closest target))
                         (.closest target (str "[" attr-name "]")))]
        (when (and matched-el
                   (or (= matched-el root)
                       (.contains root matched-el)))
          (let [children (captured-elements attr-prefix root matched-el)]
            (cond-> (merge {:dom/event-name event-name
                            :matched-el matched-el
                            :attr-name attr-name
                            :attr-value (.getAttribute matched-el attr-name)}
                           (copied-pavlov-attrs attr-prefix matched-el))
              children
              (assoc :dom/children children)))))
      :clj nil)))

(def default-dom-opts
  {:events (set (keys built-in-default-translators))
   :attr-prefix "pavlov"
   :translators built-in-default-translators
   :prevent-default? {"submit" (constantly true)
                      "dragover" (constantly true)
                      "drop" (constantly true)}})

(defn attach-dom-events!
  "Capture events from a `root-node` and submit! them
  to a bprogram.

  Return a function of no arguments that removes the listeners and drops any
  debounced or throttled event still waiting. Call it before attaching again, for
  example on hot reload; otherwise each event is submitted twice.

  `:translators` and `:prevent-default?` are maps keyed by DOM event name. Each
  is merged over its defaults, so an entry replaces only the rule for that
  event. To allow the browser's default action for `submit`, `dragover`, or
  `drop`, pass `(constantly false)` for it in `:prevent-default?`."
  [opts]
  (let [opts' (merge default-dom-opts opts)
        attr-prefix (get opts' :attr-prefix)
        submit! (or (get opts' :submit!)
                    (get opts' :submit))
        root-node (or (get opts' :root)
                      (get opts' :root-node)
                      #?(:cljs js/document
                         :clj nil))
        resolve (if (contains? opts :resolve)
                  (get opts :resolve)
                  (partial default-resolve-from-attributes attr-prefix))
        event-scheduler (scheduler/make-event-scheduler
                         {:set-timeout! (get opts' :set-timeout!)
                          :clear-timeout! (get opts' :clear-timeout!)
                          :attr-prefix attr-prefix})
        schedule! (get event-scheduler :schedule!)
        cancel-waiting! (get event-scheduler :cancel!)
        translators (merge (get default-dom-opts :translators)
                           (get opts' :translators))
        prevent-default-rules (merge (get default-dom-opts :prevent-default?)
                                     (get opts' :prevent-default?))]
    #?(:cljs
       (let [make-handler
             (fn [event-name]
               (fn [native-event]
                 (when-let [context (resolve native-event)]
                   (when-let [translator (get translators event-name)]
                     (let [dom-event-type (get context :dom/event-name)
                           prevent-default? (get prevent-default-rules dom-event-type)]
                       (when (and prevent-default?
                                  (prevent-default? native-event))
                         (.preventDefault native-event))
                       (schedule! {:native-event native-event
                                   :context context
                                   :translator translator
                                   :submit! submit!}))))))
             listeners (mapv (fn [event-name] [event-name (make-handler event-name)])
                             (get opts' :events))]
         (doseq [[event-name handler] listeners]
           (.addEventListener root-node event-name handler))
         (fn detach! []
           (doseq [[event-name handler] listeners]
             (.removeEventListener root-node event-name handler))
           (cancel-waiting!)))
       :clj nil)))
