(ns pavlov-data-grid.client.resume
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn make-resume-bthread
  "Send each grid's view to the server when a connection opens, because the server
  starts anew with each one. The grids load nothing before they have it.

  - `views` is a map of grid ID to the view in the page's address. After that,
    the server says what each grid shows
  - `grid-ids` are the grids on the page. One without a view gets an empty one,
    which is the default"
  [grid-ids views]
  (b/step
   (fn [state event]
     (let [event-type (:type event)
           state (or state {:connected? false :views views :waiting []})
           ;; An address from outside the program, or a view that was confirmed.
           state (cond
                   (= :pavlov.web.server/connected event-type)
                   (assoc state :connected? true :waiting (vec grid-ids))

                   (= :pavlov.web.server/disconnected event-type)
                   (assoc state :connected? false :waiting [])

                   (= :data-grid.client/address-opened event-type)
                   (assoc state
                          :views (:views event)
                          :waiting (if (:connected? state) (vec grid-ids) []))

                   (= :data-grid.client/view-confirmed event-type)
                   (assoc-in state [:views (:grid/id event)] (:params event))

                   ;; Our own request.
                   (= :pavlov.web.server/send-event event-type)
                   (update state :waiting (fn [waiting] (vec (rest waiting))))

                   :else state)
           grid-id (first (:waiting state))]
       [state
        (cond-> {:wait-on #{:pavlov.web.server/connected
                            :pavlov.web.server/disconnected
                            :data-grid.client/address-opened
                            :data-grid.client/view-confirmed}}
          grid-id
          (assoc :request #{{:type :pavlov.web.server/send-event
                             :event {:type :data-grid/resume-requested
                                     :grid/id grid-id
                                     :params (get (:views state) grid-id [])}}}))]))))
