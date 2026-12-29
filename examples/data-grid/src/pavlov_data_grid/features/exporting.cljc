(ns pavlov-data-grid.features.exporting
  "Download the rows as CSV: all that match, on every page, or those that are selected.

  This only says what to export. `pavlov-data-grid.export` has the rows ready at an address
  that works once, and the browser downloads them from there."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private config-entries
  {:grid [[:export {:optional true}
           [:map {:closed true}
            [:max-rows {:optional true :default 100000} [:int {:min 1}]]
            [:timeout-seconds {:optional true :default 60} [:int {:min 1}]]]]]})

(defn- client-events
  [{:keys [export]}]
  (when export
    {:data-grid/export-clicked [[:selected? {:optional true} :boolean]]}))

(defn- status-op
  [grid-id text]
  (view/set-property grid-id "data-grid__export-status" "textContent" text))

(defn- limit-text
  "Say so if the file does not have all rows. `total` is nil if it is unknown."
  [{{:keys [max-rows]} :export} total]
  (let [limit (view/grouped-digits max-rows)]
    (cond
      (nil? total) (str "The file has at most " limit " rows")
      (< max-rows total) (str "The file has the first " limit " of "
                              (view/grouped-digits total) " rows")
      :else "")))

(defn- make-export-bthread
  "Prepare one download and start it. The next one ends this."
  [grid-id request-id export text]
  (b/scenario
   [{:request #{(assoc export :type :data-grid/export-requested
                       :grid/id grid-id :request/id request-id)}}
    {:wait-where {:data-grid/export-ready {:grid/id grid-id :request/id request-id}}}
    (fn [{{:keys [url]} :event}]
      {:bid {:request #{(view/send-ops
                         [(status-op grid-id text)
                          (view/set-property grid-id "data-grid__download" "href" url)
                          {:selector (view/selector grid-id "data-grid__download")
                           :kind :call :member "click" :args []}])}}})
    ;; It is about the rows as they were.
    {:wait-where {:data-grid/part-changed {:grid/id grid-id}}}
    {:request #{(view/send-ops [(status-op grid-id "")])}}]
   {:until-where {:data-grid/export-clicked {:grid/id grid-id}}}))

(defn- make-exporting-bthread
  "Remember the view, the selection and the total, and start a bthread for each click."
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [parts row-keys total request-id] :as state}
           (cond-> (or state {:parts {} :row-keys [] :total nil :request-id 1})
             (= :data-grid/part-changed (:type event))
             (assoc-in [:parts (:part event)] (:value event))

             (view/affects? event #{:rows})
             (assoc :total nil)

             ;; A number of groups says nothing about that of the rows.
             (= :data-grid/total-changed (:type event))
             (assoc :total (when-not (:group-by event) (:total event)))

             (= :data-grid/selection-changed (:type event))
             (assoc :row-keys (:row-keys event)))
           waiting {:wait-where {:data-grid/part-changed {:grid/id grid-id}
                                 :data-grid/total-changed {:grid/id grid-id}
                                 :data-grid/selection-changed {:grid/id grid-id}
                                 :data-grid/export-clicked {:grid/id grid-id}}}]
       (if (= :data-grid/export-clicked (:type event))
         (let [selected? (:selected? event)]
           [(assoc state :request-id (inc request-id))
            (assoc waiting :bthreads
                   {[grid-id :export request-id]
                    (make-export-bthread grid-id request-id
                                         (cond-> {:parts parts}
                                           selected? (assoc :row-keys row-keys))
                                         (limit-text config (if selected?
                                                              (count row-keys)
                                                              total)))})])
         [state waiting])))))

(defn- make-bthreads
  [grid-id {:keys [export] :as config}]
  (when export
    {:exporting (make-exporting-bthread grid-id config)}))

(defn- button
  [grid-id text title event]
  [:button {:class "data-grid__button data-grid__export-csv"
            :type "button"
            :title title
            :pavlov-on-click view/message-type
            :pavlov-send (view/message (merge {:type :data-grid/export-clicked
                                               :grid/id grid-id}
                                              event))}
   text])

(defn- selection-controls
  [grid-id {:keys [export]}]
  (when export
    (button grid-id "Export" "Download the selected rows as CSV" {:selected? true})))

(defn- controls
  [grid-id {:keys [export]}]
  (when export
    [:div {:class "data-grid__export"}
     (button grid-id "Export CSV" "Download all rows that match, from every page" nil)
     [:span {:class "data-grid__export-status" :role "status"}]
     [:a {:class "data-grid__download" :download "" :hidden true}]]))

(def feature
  {:id :exporting
   :config config-entries
   :client-events client-events
   :bthreads make-bthreads
   :selection-controls selection-controls
   :controls controls})
