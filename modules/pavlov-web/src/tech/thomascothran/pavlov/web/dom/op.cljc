(ns tech.thomascothran.pavlov.web.dom.op
  "Private DOM op implementation namespace. This namespace is intended for use
  only by `tech.thomascothran.pavlov.web.dom`."
  (:require [tech.thomascothran.pavlov.event :as event]
            [tech.thomascothran.pavlov.web.dom.interop :as interop]))

#?(:cljs
   (defn- error
     [& args]
     (.error js/console (apply str "[pavlov.web.dom.op] " args))))

#?(:cljs
   (defn- call-member!
     [dom-node member args]
     (.apply (aget dom-node member) dom-node (into-array args))))

#?(:cljs
   (defn- reorder-children!
     "Put the children named by `child-ids` in that order, in the places those
     same children hold now. Everything else in `dom-node` stays where it is.
     IDs that match no child are ignored."
     [dom-node child-ids]
     (let [children (interop/collection-seq (.-children dom-node))
           children-by-id (reduce (fn [acc child]
                                    (let [child-id (.-id child)]
                                      (if (seq child-id)
                                        (assoc acc child-id child)
                                        acc)))
                                  {}
                                  children)
           ordered-children (vec (keep #(get children-by-id %) (distinct child-ids)))
           listed (set ordered-children)
           places (filterv #(contains? listed %) children)
           moves (into []
                       (remove (fn [[place child]] (identical? place child)))
                       (map vector places ordered-children))
           ;; Mark every place before moving anything, because each move takes a
           ;; child out of another place.
           marked-moves (mapv (fn [[place child]]
                                (let [marker (.createComment (.-ownerDocument dom-node) "")]
                                  (.insertBefore dom-node marker place)
                                  [marker child]))
                              moves)]
       (doseq [[marker child] marked-moves]
         (.replaceChild dom-node child marker)))))

#?(:cljs
   (defn- query-dom-nodes
     [query-selector selector]
     (if selector
       (interop/collection-seq (query-selector selector))
       [])))

#?(:cljs
   (defn- check-known!
     "Throw unless `value` is one of `known`, so that a typo is reported."
     [description known value]
     (when-not (contains? known value)
       (throw (js/Error. (str "Unknown " description ": " (pr-str value)))))))

(def ^:private node-op-kinds #{:set :call :reorder-children})

#?(:cljs
   (defn- run-node-op!
     [dom-node op]
     (let [kind (get op :kind)
           member (get op :member)
           args (when (= :call kind)
                  (get op :args))
           child-ids (when (= :reorder-children kind)
                       (get op :child-ids))
           value (when (= :set kind)
                   (get op :value))]
       (case kind
         :set (unchecked-set dom-node member value)
         :call (call-member! dom-node member args)
         :reorder-children (reorder-children! dom-node child-ids)))))

#?(:cljs
   (defn- apply-local-mutation!
     [fragment op]
     (check-known! "DOM op kind" node-op-kinds (get op :kind))
     (doseq [dom-node (query-dom-nodes #(.querySelectorAll fragment %) (get op :local-selector))]
       (run-node-op! dom-node op))))

#?(:cljs
   (defn- attach-fragment!
     [query-selector fragment attach]
     (let [selector (get attach :selector)
           position (get attach :position :append)]
       (check-known! "attach position" #{:append :prepend :replace-children} position)
       (doseq [dom-node (query-dom-nodes query-selector selector)]
         (let [fragment' (.cloneNode fragment true)]
           (case position
             :prepend (call-member! dom-node "prepend" [fragment'])
             :replace-children (call-member! dom-node "replaceChildren" [fragment'])
             :append (call-member! dom-node "append" [fragment'])))))))

#?(:cljs
   (defn- instantiate-fragment!
     [query-selector op]
     (let [source (get op :source)
           source-kind (get source :kind)
           source-selector (get source :selector)
           mutations (get op :mutations [])
           attach (get op :attach)]
       (check-known! "fragment source kind" #{:template} source-kind)
       (doseq [template-node (query-dom-nodes query-selector source-selector)]
         (let [fragment (.cloneNode (.-content template-node) true)]
           (doseq [mutation mutations]
             (apply-local-mutation! fragment mutation))
           (attach-fragment! query-selector fragment attach))))))

(defn -run-op!
  [query-selector event]
  #?(:cljs
     (let [selector (get event :selector)
           kind (get event :kind)]
       (if (= :instantiate-fragment kind)
         (instantiate-fragment! query-selector event)
         (do (check-known! "DOM op kind" node-op-kinds kind)
             (doseq [dom-node (query-dom-nodes query-selector selector)]
               (run-node-op! dom-node event)))))
     :clj nil))

(defn- event->ops
  [event]
  (case (event/type event)
    :pavlov.web.dom/op [event]
    :pavlov.web.dom/ops (get event :ops [])
    []))

(defn- try-op!
  "Run one op. Return nil, or a description of the failure if it throws."
  [query-selector op]
  (try
    (-run-op! query-selector op)
    nil
    (catch #?(:clj Throwable :cljs :default) e
      (let [message (or (ex-message e) (str e))]
        #?(:cljs
           (error "failed op selector=" (pr-str (:selector op))
                  " kind=" (pr-str (:kind op))
                  " member=" (pr-str (:member op))
                  " error=" message)
           :clj nil)
        {:op op
         :error {:message message}}))))

(defn -run-ops!
  "Run every op in `event`, even after one fails. Return a vector of
  `{:op op :error {:message message}}`, one for each op that threw."
  [query-selector event]
  (reduce (fn [failures op]
            (if-let [failure (try-op! query-selector op)]
              (conj failures failure)
              failures))
          []
          (event->ops event)))
