(ns pavlov-data-grid.client.copy-rows
  "Copy the selected rows of a grid, and say what was copied.

  Only the browser has the clipboard, and only the server has the rows. A browser allows a
  copy only just after a click or a key, so `pavlov-data-grid.client.copy-events` starts to
  write at once, and the text follows when the server answers."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn- result
  "What to say after an attempt. `text` is nil if the server had no answer."
  [text row-count written?]
  (cond
    (nil? text) "Could not load the rows to copy"
    (not written?) "The browser did not allow the copy"
    (= 1 row-count) "Copied 1 row"
    :else (str "Copied " row-count " rows")))

(defn make-copy-rows-bthread
  "Copy for one grid at a time. A second click before the first is done adds nothing."
  []
  (b/scenario
   [{:wait-on #{:data-grid.client/copy-requested}}
    (fn [{:keys [event]}]
      {:bid {:request #{{:type :data-grid.client/copy-started}}}
       :state {:grid-id (:pavlov-grid event)}})
    (fn [{{:keys [grid-id]} :state}]
      {:bid {:request #{{:type :pavlov.web.server/send-event
                         :event {:type "data-grid/copy-requested"
                                 :grid/id grid-id}}}}})
    (fn [{{:keys [grid-id]} :state}]
      {:bid {:wait-on #{:pavlov.web.server/disconnected}
             :wait-where {:data-grid.client/copy-answered {:grid/id grid-id}}}})
    (fn [{:keys [event state]}]
      {:bid {:request #{{:type :data-grid.client/copy-loaded
                         :text (:text event)}}}
       :state (assoc state :text (:text event) :row-count (:count event))})
    {:wait-on #{:data-grid.client/copy-finished}}
    (fn [{:keys [event] {:keys [grid-id text row-count]} :state}]
      {:bid {:request #{{:type :data-grid.client/copied
                         :grid/id grid-id
                         :message (result text row-count (:written? event))}}}
       :next-step :first})]))

(defn- status-op [grid-id text]
  {:selector (str "[data-grid-id=\"" grid-id "\"] .data-grid__copy-status")
   :kind :set
   :member "textContent"
   :value text})

(defn make-copy-status-bthread
  "Show the `:message` of `:data-grid.client/copied` until the next, or until
  `:data-grid.client/copied-long-ago`."
  []
  (b/step
   (fn [shown event]
     (let [grid-id (when (= :data-grid.client/copied (:type event)) (:grid/id event))
           ops (case (:type event)
                 :data-grid.client/copied
                 (cond-> [(status-op grid-id (:message event))]
                   (and shown (not= shown grid-id)) (conj (status-op shown "")))

                 :data-grid.client/copied-long-ago
                 (when shown [(status-op shown "")])

                 nil)]
       [(or grid-id (when-not (= :data-grid.client/copied-long-ago (:type event)) shown))
        (cond-> {:wait-on #{:data-grid.client/copied
                            :data-grid.client/copied-long-ago}}
          ops (assoc :request #{{:type :pavlov.web.dom/ops :ops ops}}))]))))
