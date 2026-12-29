(ns pavlov-data-grid.view
  "Event constructors and small helpers that the core and the features share.
  Everything here is a pure function."
  (:require [clojure.string :as str]))

(defn part-changed
  "A feature's new state, for the query. `:affects` says what kind of change it
  is, so that others can react without knowing the feature. It is a set of:
  - `:rows`, which rows match, or how they are grouped
  - `:order`
  - `:columns`
  - `:page`

  It is empty when a feature only announces where it starts."
  [grid-id part value affects]
  {:type :data-grid/part-changed
   :grid/id grid-id
   :part part
   :value value
   :affects affects})

(defn affects?
  "True if `event` is a part changing in a way that is one of `kinds`."
  [event kinds]
  (and (= :data-grid/part-changed (:type event))
       (boolean (some kinds (:affects event)))))

(defn send-ops
  "Ask the browser to apply DOM ops."
  [ops]
  {:type :pavlov.web.server/send-event
   :event {:type :pavlov.web.dom/ops
           :ops (vec ops)}})

(defn selector
  "Match a class within one grid."
  [grid-id class]
  (str "[data-grid-id=\"" (name grid-id) "\"] ." class))

(defn set-property
  [grid-id class property value]
  {:selector (selector grid-id class)
   :kind :set
   :member property
   :value value})

(defn set-attribute
  [grid-id class attribute value]
  {:selector (selector grid-id class)
   :kind :call
   :member "setAttribute"
   :args [attribute (str value)]})

(defn message
  "The value of an element's `pavlov-send` attribute: the event it sends to the
  server. If the element is an input, the browser adds what is in it, as
  `:value`."
  [event]
  (pr-str event))

(def message-type
  "The browser event that asks for an element's `pavlov-send` to be sent. An
  element names it in `pavlov-on-click`, `pavlov-on-change` and so on."
  ":data-grid.client/message")

(defn grouped-digits
  "1234567 as \"1,234,567\"."
  [n]
  (str/replace (str n) #"\B(?=(\d{3})+$)" ","))
