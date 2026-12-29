(ns pavlov-data-grid.client
  "The browser's side of a page of grids. Compiled with Squint, which has no
  keywords: they are strings here, and in the events sent to the server."
  (:require [pavlov-data-grid.client.active-cell-events :as active-cell-events]
            [pavlov-data-grid.client.address :as address]
            [pavlov-data-grid.client.bthreads :as bthreads]
            [pavlov-data-grid.client.connection-events :as connection-events]
            [pavlov-data-grid.client.copy-events :as copy-events]
            [pavlov-data-grid.client.drag-events :as drag-events]
            [pavlov-data-grid.client.resize-events :as resize-events]
            [pavlov-data-grid.client.translate-click :refer [translate-click]]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.web.client.websocket-connection :as websocket-connection]
            [tech.thomascothran.pavlov.web.dom :as dom]))

(defn- grid-ids-on-page []
  (mapv #(.getAttribute % "data-grid-id")
        (js/Array.from (.querySelectorAll js/document "[data-grid-id]"))))

(defn- fragment []
  (.slice (.-hash js/location) 1))

(defn- replace-address!
  "Replace the address, and do not add one to the history. The Back button then
  leaves the page, and does not undo filters one by one."
  [event _program]
  (when (= :data-grid.client/address-changed (:type event))
    (let [fragment (:fragment event)]
      (.replaceState js/history (.-state js/history) ""
                     (str (.-pathname js/location)
                          (.-search js/location)
                          (when (seq fragment) (str "#" fragment)))))))

(defn init!
  "Connect the page to its server at `:ws-path`. Return a function that closes
  the connection and stops listening to the page.

  The page's address keeps what each grid shows, in the part after the `#`. Set
  `:address?` to false if the page uses that part for something else."
  [{:keys [ws-path address?] :or {address? true}}]
  (let [grid-ids (grid-ids-on-page)
        views (if address? (address/fragment->views grid-ids (fragment)) {})
        !program (atom nil)
        submit! (fn [event] (bp/submit-event! @!program event))
        {:keys [bridge-bthread transport start! cleanup!]}
        (websocket-connection/make-browser-websocket-connection!
         {:ws-path ws-path
          :submit! submit!
          :heartbeat-interval-ms 20000})
        cells (active-cell-events/make-cells submit!)
        clipboard (copy-events/make-clipboard submit!)
        outage (connection-events/make-outage submit!)]
    (reset! !program
            (bp/make-program!
             (assoc (bthreads/make-bthreads
                     {:grid-ids grid-ids :views views :address? address?})
                    :dom-op (dom/make-dom-op-bthread #(.querySelectorAll js/document %))
                    :dom-event-redirect (dom/make-dom-event-redirect-bthread)
                    :server-bridge bridge-bthread)
             {:subscribers {:active-cell (:move! cells)
                            :address replace-address!
                            :clipboard (:follow! clipboard)
                            :outage (:follow! outage)}}))
    (start!)
    (let [detach! (dom/attach-dom-events!
                   {:submit! submit!
                    :translators {"click" translate-click}})
          detach-cells! ((:attach! cells))
          detach-clipboard! ((:attach! clipboard))
          detach-drag! (drag-events/attach! submit!)
          detach-resize! (resize-events/attach! submit!)
          ;; A link to another view of this page does not load the page again.
          open-address! (fn []
                          (submit! {:type :data-grid.client/address-opened
                                    :views (address/fragment->views grid-ids (fragment))}))
          ;; Without a network the socket stays open, and only the heartbeat would show it,
          ;; after 20 to 40 seconds. The browser often knows at once.
          leave-network! (fn [] ((:close! transport)))]
      (.addEventListener js/window "offline" leave-network!)
      (when address?
        (.addEventListener js/window "hashchange" open-address!))
      (fn []
        (.removeEventListener js/window "hashchange" open-address!)
        (.removeEventListener js/window "offline" leave-network!)
        (detach!)
        (detach-cells!)
        (detach-clipboard!)
        (detach-drag!)
        (detach-resize!)
        ((:stop! outage))
        (cleanup!)))))
