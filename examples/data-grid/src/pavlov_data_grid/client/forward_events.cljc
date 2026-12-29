(ns pavlov-data-grid.client.forward-events
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn make-forward-events-bthread
  "Send what an element has in its `pavlov-send` attribute to the server, when the
  event named by its `pavlov-on-click` or similar is
  `:data-grid.client/message`. The markup says what to send, so this does not
  change when the grid gains a feature.

  Each is sent once. If there is no connection it is dropped, and not kept for
  later: the page may be a different one by then."
  []
  (b/step
   (fn [_state event]
     [nil (cond-> {:wait-on #{:data-grid.client/message}}
            (= :data-grid.client/message (:type event))
            (assoc :request
                   #{{:type :pavlov.web.server/send-event
                      :event {:type :data-grid.client/message
                              :event (:pavlov-send event)
                              :value (:value (:dom/input event))
                              :shift? (:data-grid.client/shift? event)
                              :dropped (:data-grid.client/dropped event)}}}))])))
