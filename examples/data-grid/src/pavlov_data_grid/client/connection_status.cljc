(ns pavlov-data-grid.client.connection-status
  "Switch the grids off while there is no connection, and say so if that lasts.

  Only the browser can do this: the server cannot report its own absence. All grids of a
  page share one connection, so this does the same to each.

  It does not block the user's events. Pavlov keeps an event that is blocked, and would do
  all that the user clicked as soon as the connection is back. `inert` keeps the browser
  from making events in the first place."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private controls
  "The grid itself is not `inert`, or a screen reader could not read the message in it.
  Neither is the table, so that the user can still scroll what they were reading."
  (str ".data-grid__toolbar, .data-grid__header, .data-grid__body, .data-grid__notice,"
       " .data-grid__footer, .data-grid__selection"))

(defn- set-property [selector property value]
  {:selector selector :kind :set :member property :value value})

(defn- apply-ops [ops]
  {:request #{{:type :pavlov.web.dom/ops :ops ops}}})

(defn- say-ops
  "The state is for CSS."
  [state text]
  [{:selector ".data-grid" :kind :call :member "setAttribute"
    :args ["data-connection" state]}
   (set-property ".data-grid__connection" "textContent" text)])

(defn- without-connection
  "Wait for the connection. The state is true if there was one before."
  [{:keys [event state]}]
  (let [event-type (:type event)]
    (cond
      (= :pavlov.web.server/connected event-type)
      {:state true
       :bid (apply-ops (into [(set-property controls "inert" false)]
                             (say-ops "open" "")))}

      (= :data-grid.client/outage-lasted event-type)
      {:bid (apply-ops (say-ops "lost" (if state
                                         "Connection lost. Reconnecting…"
                                         "Connecting…")))
       :next-step :current}

      ;; Our own request.
      :else
      {:bid {:wait-on #{:pavlov.web.server/connected
                        :data-grid.client/outage-lasted}}
       :next-step :current})))

(defn make-connection-status-bthread
  "It announces `:data-grid.client/grids-stopped` just before the grids stop, and
  `:data-grid.client/grids-resumed` when they work again.
  `pavlov-data-grid.client.connection-events` then submits
  `:data-grid.client/outage-lasted`, unless the connection was back sooner."
  []
  (b/scenario
   [{:request #{{:type :data-grid.client/grids-stopped}}}
    (apply-ops [(set-property controls "inert" true)])
    without-connection
    {:request #{{:type :data-grid.client/grids-resumed}}}
    (fn [_]
      {:bid {:wait-on #{:pavlov.web.server/disconnected}}
       :next-step :first})]))
