(ns pavlov-data-grid.features.copying
  "Give the browser the selected rows as text, for its clipboard. They may be on any page, so
  the browser does not have them.

  `pavlov-data-grid.client.copy-rows` asks for them, and waits for the answer. A cell needs
  no server: `pavlov-data-grid.client.copy-events` copies what it shows."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- client-events
  [{:keys [selection]}]
  (when selection
    {:data-grid/copy-requested []}))

(defn- make-copy-bthread
  "Answer one request, with `nil` for the text if it fails. The next request ends this one."
  [grid-id {:keys [rows->text]} request-id parts row-keys]
  (let [query {:grid/id grid-id :purpose :copy :request/id request-id}]
    (b/scenario
     [(fn [_]
        {:bid {:request #{(assoc query :type :data-grid/query-requested
                                 :parts parts
                                 :row-keys row-keys)}}})
      {:wait-where {:data-grid/rows-loaded query
                    :data-grid/query-failed query}}
      (fn [{{:keys [type columns rows]} :event}]
        {:bid {:request #{{:type :pavlov.web.server/send-event
                           :event {:type :data-grid.client/copy-answered
                                   :grid/id grid-id
                                   :count (count rows)
                                   :text (when (= :data-grid/rows-loaded type)
                                           (rows->text columns rows))}}}}})]
     {:until-where {:data-grid/copy-requested {:grid/id grid-id}}})))

(defn- make-copying-bthread
  "Remember the view and the selection, and start a bthread for each request."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [parts row-keys request-id] :as state}
           (cond-> (or state {:parts {} :row-keys [] :request-id 1})
             (= :data-grid/part-changed (:type event))
             (assoc-in [:parts (:part event)] (:value event))

             (= :data-grid/selection-changed (:type event))
             (assoc :row-keys (:row-keys event)))
           waiting {:wait-where {:data-grid/part-changed {:grid/id grid-id}
                                 :data-grid/selection-changed {:grid/id grid-id}
                                 :data-grid/copy-requested {:grid/id grid-id}}}]
       (if (= :data-grid/copy-requested (:type event))
         [(assoc state :request-id (inc request-id))
          (assoc waiting :bthreads
                 {[grid-id :copy request-id]
                  (make-copy-bthread grid-id config request-id parts row-keys)})]
         [state waiting])))))

(defn- make-bthreads
  [grid-id {:keys [selection] :as config}]
  (when selection
    {:copying (make-copying-bthread grid-id config)}))

(defn- selection-controls
  [grid-id _config]
  [:button {:class "data-grid__button data-grid__copy"
            :type "button"
            :aria-keyshortcuts "Control+C Meta+C"
            :title "Copy, to paste into a spreadsheet"
            :pavlov-grid (name grid-id)
            :pavlov-on-click ":data-grid.client/copy-requested"}
   "Copy"])

(defn- controls
  "What the browser says after copying rows, or a cell."
  [_grid-id _config]
  [:span {:class "data-grid__copy-status" :role "status"}])

(def feature
  {:id :copying
   :client-events client-events
   :bthreads make-bthreads
   :selection-controls selection-controls
   :controls controls})
