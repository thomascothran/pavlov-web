(ns pavlov-web-example.client-events
  "Check the events that browsers send, before the server acts on them.

  A client can send anything, whatever the page's own code does. Squint clients
  also send keywords as strings, because Squint has no keywords. One Malli schema
  takes care of both."
  (:require [malli.core :as m]
            [malli.transform :as mt]))

(def event-type
  "Dispatch function for a `:multi` schema of client events."
  (comp keyword :type))

(def ^:private transformer
  (mt/transformer
   ;; Strings become keywords where the schema has a keyword.
   mt/json-transformer
   mt/strip-extra-keys-transformer))

(defn make-parser
  "Return a function that takes a client's message. It returns the event, with
  only the keys in `schema`, or nil if the message does not match."
  [schema]
  (let [decode (m/decoder schema transformer)
        valid? (m/validator schema)]
    (fn [message]
      (let [event (decode message)]
        (when (valid? event)
          event)))))
