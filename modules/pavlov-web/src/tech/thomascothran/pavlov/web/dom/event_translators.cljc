(ns tech.thomascothran.pavlov.web.dom.event-translators
  (:require [tech.thomascothran.pavlov.web.dom.interop :as interop]))

(defn- element-identity
  [element]
  {:id (.-id element)
   :tag (.toLowerCase (.-tagName element))
   :type (when-let [element-type (.-type element)]
           element-type)})

(defn- raw-dom-type
  [context]
  (keyword "dom" (get context :dom/event-name)))

(defn- attr-prefix
  [context]
  (let [attr-name (get context :attr-name)
        event-name (get context :dom/event-name)
        suffix (when event-name
                 (str "-on-" event-name))]
    (or (when (and attr-name suffix (.endsWith attr-name suffix))
          (subs attr-name 0 (- (count attr-name) (count suffix))))
        "pavlov")))

(defn- raw-dom-context
  [context]
  (let [attr-prefix' (attr-prefix context)
        on-prefix (when attr-prefix'
                    (str attr-prefix' "-on-"))]
    (reduce-kv (fn [acc k v]
                 (if (or (= k :dom/event-name)
                         (= k :dom/children)
                         (and attr-prefix'
                              (.startsWith (name k) (str attr-prefix' "-"))))
                   (assoc acc
                          k
                          (if (and (keyword? k)
                                   on-prefix
                                   (.startsWith (name k) on-prefix)
                                   (string? v)
                                   (.startsWith v ":")
                                   (< 1 (count v)))
                            (keyword (subs v 1))
                            v))
                   acc))
               {}
               context)))

(def ^:private valueless-form-element-types
  #{"button" "fieldset" "image" "object" "output" "reset" "submit"})

#?(:cljs
   (defn- form-controls-by-name
     [form]
     (->> (interop/collection-seq (.-elements form))
          (filter #(and (seq (.-name %))
                        (not (contains? valueless-form-element-types (.-type %)))))
          (group-by #(.-name %)))))

#?(:cljs
   (defn- can-have-several-values?
     [controls]
     (or (some #(contains? #{"checkbox" "select-multiple"} (.-type %)) controls)
         (< 1 (count (remove #(= "radio" (.-type %)) controls))))))

#?(:cljs
   (defn- submitted-values
     "The values a browser would submit for `control-name`, in order."
     [form-data control-name controls]
     (if (some #(= "file" (.-type %)) controls)
       ;; FormData has File objects here, which are not plain data.
       (mapv #(.-value %) (remove #(.matches % ":disabled") controls))
       (vec (interop/collection-seq (.getAll form-data control-name))))))

(defn- serialize-form-values
  "Return a map of control name, as a keyword, to value, for the controls a
  browser would submit.

  Names must be valid keywords, such as `first-name`. One with a space or
  brackets makes an EDN message that the server cannot read.

  Whether a value is a vector depends on the form, not on what the user picked.
  It is a vector, possibly empty, for every checkbox, for `<select multiple>`,
  and for a name shared by several controls. Radio buttons share a name but have
  one value, so theirs is a string, like that of any other control."
  [form]
  #?(:cljs
     (let [FormData (.. form -ownerDocument -defaultView -FormData)
           form-data (new FormData form)]
       (reduce (fn [acc entry]
                 (let [control-name (first entry)
                       control-key (keyword control-name)
                       controls (second entry)
                       values (submitted-values form-data control-name controls)]
                   (cond
                     (every? #(.matches % ":disabled") controls) acc
                     (can-have-several-values? controls) (assoc acc control-key values)
                     (seq values) (assoc acc control-key (first values))
                     :else acc)))
               {}
               (form-controls-by-name form)))
     :clj
     (throw (ex-info "serialize-form-values is only available in cljs"
                     {:translator `serialize-form-values}))))

(defn- submitter-identity
  [native-event]
  #?(:cljs
     (when-let [submitter (.-submitter native-event)]
       {:id (.-id submitter)
        :name (.-name submitter)
        :value (.-value submitter)})
     :clj
     (throw (ex-info "submitter-identity is only available in cljs"
                     {:translator `submitter-identity}))))

(defn default-input-translator
  [native-event context]
  #?(:cljs
     (let [target (.-target native-event)
           target-type (.-type target)
           input-payload {:name (.-name target)
                          :value (.-value target)
                          :target (element-identity target)}
           input-payload (if (#{"checkbox" "radio"} target-type)
                           (assoc input-payload :checked? (.-checked target))
                           input-payload)]
       (assoc (raw-dom-context context)
              :type (raw-dom-type context)
              :dom/input input-payload))
     :clj
     (throw (ex-info "default-input-translator is only available in cljs"
                     {:translator `default-input-translator}))))

(defn default-submit-translator
  [native-event context]
  #?(:cljs
     (let [form (.-target native-event)
           values (serialize-form-values form)
           submitter (submitter-identity native-event)]
       (assoc (raw-dom-context context)
              :type (raw-dom-type context)
              :dom/form (cond-> {:values values}
                          submitter (assoc :submitter submitter))))
     :clj
     (throw (ex-info "default-submit-translator is only available in cljs"
                     {:translator `default-submit-translator}))))

(defn default-reset-translator
  [native-event context]
  #?(:cljs
     (let [form (.-target native-event)
           values (serialize-form-values form)]
       (assoc (raw-dom-context context)
              :type (raw-dom-type context)
              :dom/form {:values values}))
     :clj
     (throw (ex-info "default-reset-translator is only available in cljs"
                     {:translator `default-reset-translator}))))

(defn default-click-translator
  [native-event context]
  #?(:cljs
     (let [target (.-target native-event)
           matched-el (:matched-el context)]
       (assoc (raw-dom-context context)
              :type (raw-dom-type context)
              :dom/target (element-identity target)
              :dom/matched (select-keys (element-identity matched-el) [:id :tag])))
     :clj
     (throw (ex-info "default-click-translator is only available in cljs"
                     {:translator `default-click-translator}))))

(defn default-focus-translator
  [native-event context]
  #?(:cljs
     (let [target (.-target native-event)
           matched-el (:matched-el context)
           related-target (.-relatedTarget native-event)]
       (cond-> (assoc (raw-dom-context context)
                      :type (raw-dom-type context)
                      :dom/target (element-identity target)
                      :dom/matched (select-keys (element-identity matched-el) [:id :tag]))
         related-target
         (assoc :dom/related-target (element-identity related-target))))
     :clj
     (throw (ex-info "default-focus-translator is only available in cljs"
                     {:translator `default-focus-translator}))))

(defn default-keydown-translator
  "`:composing?` in `:dom/key` is true while the user is composing text, for
  example in Japanese or Chinese. Enter then accepts the text, so a bthread that
  acts on Enter should ignore it."
  [native-event context]
  #?(:cljs
     (let [target (.-target native-event)
           matched-el (:matched-el context)]
       (assoc (raw-dom-context context)
              :type (raw-dom-type context)
              :dom/target (element-identity target)
              :dom/matched (select-keys (element-identity matched-el) [:id :tag])
              :dom/key {:key (.-key native-event)
                        :code (.-code native-event)
                        :alt? (.-altKey native-event)
                        :ctrl? (.-ctrlKey native-event)
                        :meta? (.-metaKey native-event)
                        :shift? (.-shiftKey native-event)
                        :repeat? (.-repeat native-event)
                        :composing? (boolean (.-isComposing native-event))}))
     :clj
     (throw (ex-info "default-keydown-translator is only available in cljs"
                     {:translator `default-keydown-translator}))))

(defn- data-transfer-types
  [data-transfer]
  #?(:cljs
     (when-let [types (some-> data-transfer .-types interop/collection-seq seq)]
       (vec types))
     :clj
     (throw (ex-info "data-transfer-types is only available in cljs"
                     {:translator `data-transfer-types}))))

(defn- data-transfer-items
  [data-transfer]
  #?(:cljs
     (when-let [items (some-> data-transfer .-items interop/collection-seq seq)]
       (mapv (fn [item]
               {:kind (.-kind item)
                :type (.-type item)})
             items))
     :clj
     (throw (ex-info "data-transfer-items is only available in cljs"
                     {:translator `data-transfer-items}))))

(defn- drag-payload
  [native-event]
  (let [data-transfer (.-dataTransfer native-event)
        types (data-transfer-types data-transfer)
        items (data-transfer-items data-transfer)]
    (cond-> {:client-x (.-clientX native-event)
             :client-y (.-clientY native-event)
             :alt? (.-altKey native-event)
             :ctrl? (.-ctrlKey native-event)
             :meta? (.-metaKey native-event)
             :shift? (.-shiftKey native-event)}
      data-transfer
      (assoc :drop-effect (.-dropEffect data-transfer)
             :effect-allowed (.-effectAllowed data-transfer))

      types
      (assoc :types types)

      items
      (assoc :items items))))

(defn- default-draglike-translator
  [native-event context]
  (let [target (.-target native-event)
        matched-el (:matched-el context)]
    (assoc (raw-dom-context context)
           :type (raw-dom-type context)
           :dom/target (element-identity target)
           :dom/matched (select-keys (element-identity matched-el) [:id :tag])
           :dom/drag (drag-payload native-event))))

(defn default-drag-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-drag-translator is only available in cljs"
                     {:translator `default-drag-translator}))))

(defn default-dragenter-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-dragenter-translator is only available in cljs"
                     {:translator `default-dragenter-translator}))))

(defn default-dragstart-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-dragstart-translator is only available in cljs"
                     {:translator `default-dragstart-translator}))))

(defn default-dragover-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-dragover-translator is only available in cljs"
                     {:translator `default-dragover-translator}))))

(defn default-dragend-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-dragend-translator is only available in cljs"
                     {:translator `default-dragend-translator}))))

(defn default-dragleave-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-dragleave-translator is only available in cljs"
                     {:translator `default-dragleave-translator}))))

(defn default-drop-translator
  [native-event context]
  #?(:cljs
     (default-draglike-translator native-event context)
     :clj
     (throw (ex-info "default-drop-translator is only available in cljs"
                     {:translator `default-drop-translator}))))
