(ns pavlov-data-grid.client.connection-events
  "The page's side of the `connection-status` bthread: it has the clock, and gives the focus
  back that `inert` takes away.")

(def ^:private patience-ms
  "How long to say nothing. The first attempt to reconnect is usually sooner than this, so
  a short drop does not flash."
  500)

(defn- focused-in-grid []
  (let [element (.-activeElement js/document)]
    (when (some-> element (.closest "[data-grid-id]"))
      element)))

(defn- focus-nowhere? []
  (let [element (.-activeElement js/document)]
    (or (nil? element) (= (.-body js/document) element))))

(defn make-outage
  "Return `:follow!`, a subscriber, and `:stop!`, which ends the clock."
  [submit!]
  (let [!timer (atom nil)
        !held (atom nil)
        stop! (fn []
                (js/clearTimeout @!timer)
                (reset! !timer nil))]
    {:follow! (fn [event _program]
                (case (:type event)
                  :data-grid.client/grids-stopped
                  (do (reset! !held (focused-in-grid))
                      (stop!)
                      (reset! !timer (js/setTimeout
                                      #(submit! {:type :data-grid.client/outage-lasted})
                                      patience-ms)))

                  :data-grid.client/grids-resumed
                  (let [element @!held]
                    (stop!)
                    (reset! !held nil)
                    ;; The user may have gone elsewhere by now.
                    (when (and element (.-isConnected element) (focus-nowhere?))
                      (.focus element {:preventScroll true})))

                  nil))
     :stop! stop!}))
