(ns pavlov-data-grid.client.bthreads
  "The bthreads of the browser's program that need no browser. Tests run them on the JVM,
  together with those of the server."
  (:require [pavlov-data-grid.client.active-cell :as active-cell]
            [pavlov-data-grid.client.address :as address]
            [pavlov-data-grid.client.connection-status :as connection-status]
            [pavlov-data-grid.client.copy-rows :as copy-rows]
            [pavlov-data-grid.client.drag-column :as drag-column]
            [pavlov-data-grid.client.forward-events :as forward-events]
            [pavlov-data-grid.client.resize-column :as resize-column]
            [pavlov-data-grid.client.resume :as resume]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-server-events-bthread
  "Request each event that the server sends, which are mostly DOM ops."
  []
  (b/step
   (fn [_state event]
     [nil (cond-> {:wait-on #{:pavlov.web.server/event-received}}
            (= :pavlov.web.server/event-received (:type event))
            (assoc :request #{(:event event)}))])))

(defn make-bthreads
  "Return `{name bthread}`.

  - `:grid-ids` are the grids on the page
  - `:views` is a map of grid ID to the view in the page's address
  - `:address?` is false if the address does not follow the views"
  [{:keys [grid-ids views address?]}]
  (cond->
   {:active-cell (active-cell/make-active-cell-bthread)
    :connection-status (connection-status/make-connection-status-bthread)
    :copy-rows (copy-rows/make-copy-rows-bthread)
    :copy-status (copy-rows/make-copy-status-bthread)
    :drag-column (drag-column/make-drag-column-bthread)
    :forward-events (forward-events/make-forward-events-bthread)
    :resize-column (resize-column/make-resize-column-bthread)
    :resume (resume/make-resume-bthread grid-ids views)
    :server-events (make-server-events-bthread)}
    address? (assoc :address (address/make-address-bthread grid-ids views))))
