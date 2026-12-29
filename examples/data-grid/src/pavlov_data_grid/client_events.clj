(ns pavlov-data-grid.client-events
  "Check what browsers send, before the server acts on it. A client can send
  anything, whatever the page's own code does."
  (:require [clojure.edn :as edn]
            [malli.core :as m]
            [malli.transform :as mt]))

(def ^:private transformer
  (mt/transformer
   ;; What is in an input is always a string. So are the keywords of an event that
   ;; the browser made itself, because Squint has none.
   mt/string-transformer
   mt/strip-extra-keys-transformer))

(defn- unwrap
  "The event in a message. For an element with `pavlov-send`, that is the
  attribute's text, with what is in the element if it is an input, whether the
  Shift key was down, and the column that was dropped on it."
  [{:keys [event value shift? dropped] :as message}]
  (if (string? event)
    (cond-> (edn/read-string event)
      (some? value) (assoc :value value)
      (some? shift?) (assoc :shift? shift?)
      (some? dropped) (merge (select-keys dropped [:column :before])))
    message))

(defn- event-parser
  [event-type entries]
  (let [schema (into [:map [:type [:= event-type]]] entries)
        decode (m/decoder schema transformer)
        valid? (m/validator schema)]
    (fn [event]
      (let [event (decode event)]
        (when (valid? event)
          event)))))

(defn make-parser
  "Return a function that takes a client's message, and returns the event in it,
  or nil if it is not one that is allowed.

  - `grid-events` is a map of grid ID to a map of event type to the Malli entries
    of the event, apart from its type and grid
  - `page-events` is a map of event type to entries, for the events that are not
    about one grid"
  [grid-events page-events]
  (let [parsers (into (into {}
                            (for [[event-type entries] page-events]
                              [event-type (event-parser event-type entries)]))
                      (for [[grid-id events] grid-events
                            [event-type entries] events]
                        [[grid-id event-type]
                         (event-parser event-type
                                       (cons [:grid/id [:= grid-id]] entries))]))]
    (fn [message]
      (try
        (let [event (unwrap message)
              event-type (keyword (:type event))
              parse (or (get parsers event-type)
                        (get parsers [(keyword (:grid/id event)) event-type]))]
          (when parse
            (parse event)))
        ;; Text that is not EDN, or not a map.
        (catch Exception _
          nil)
        ;; Text with too many brackets inside each other.
        (catch StackOverflowError _
          nil)))))
