(ns pavlov-data-grid.features.paging
  "The page shown, and its size.

  Two bthreads: `page` decides which page it is, and `controls` draws the pager."
  (:require [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- page-sizes
  [{:keys [page-size page-sizes]}]
  (vec (sort (distinct (conj page-sizes page-size)))))

(def ^:private config-entries
  {:grid [[:page-sizes {:optional true :default [25 50 100]}
           [:vector [:int {:min 1}]]]]})

(defn- client-events
  [config]
  {:data-grid/page-requested
   ;; A page that does not exist becomes the nearest that does. The limits only
   ;; keep the sums that follow within a long.
   [[:value [:int {:min -1000000000 :max 1000000000}]]]

   :data-grid/page-size-changed
   [[:value (into [:enum] (page-sizes config))]]})

(defn- last-page
  "The number of the last page, or nil if the total is unknown."
  [{:keys [size total]}]
  (when total
    (max 1 (quot (+ total size -1) size))))

(defn- nearest-page
  [state number]
  (cond-> (max 1 number)
    (last-page state) (min (last-page state))))

(defn- resize
  "Change the page size, and stay on the page with the row that was first."
  [{:keys [number size] :as state} new-size]
  (assoc state
         :size new-size
         :number (inc (quot (* (dec number) size) new-size))))

(defn- whole-number
  [text]
  (when (and text (re-matches #"[0-9]{1,9}" text))
    (parse-long text)))

(defn- restore
  "The page of a restored view. What a link has wrong becomes the default."
  [config event]
  (let [[number] (view/param-values event "page")
        [size] (view/param-values event "size")]
    {:number (max 1 (or (whole-number number) 1))
     :size (or (some #{(whole-number size)} (page-sizes config))
               (:page-size config))
     :total nil
     :announced nil}))

(defn- params
  [{:keys [page-size]} {:keys [number size]}]
  (cond-> []
    (not= 1 number) (conj ["page" (str number)])
    (not= page-size size) (conj ["size" (str size)])))

(defn- waiting
  "Bid for what both bthreads follow."
  [grid-id]
  {:wait-where {:data-grid/part-changed {:grid/id grid-id}
                :data-grid/view-restored {:grid/id grid-id}
                :data-grid/total-changed {:grid/id grid-id}
                :data-grid/page-requested {:grid/id grid-id}}})

(defn- make-page-bthread
  "Announce the page. Return to the first one when the rows or their order change,
  and to the last one when it turns out that there are fewer."
  [grid-id {:keys [page-size] :as config}]
  (b/step
   (fn [state event]
     (let [{:keys [announced] :as state}
           (cond-> (or state {:number 1 :size page-size :total nil :announced nil})
             (= :data-grid/page-requested (:type event))
             (as-> state (assoc state :number (nearest-page state (:value event))))

             (= :data-grid/page-size-changed (:type event))
             (resize (:value event))

             (= :data-grid/view-restored (:type event))
             (merge (restore config event))

             (= :data-grid/total-changed (:type event))
             (as-> state (let [state (assoc state :total (:total event))]
                           (assoc state :number (nearest-page state (:number state)))))

             (view/affects? event #{:rows})
             (assoc :total nil)

             (view/affects? event #{:rows :order})
             (assoc :number 1)

             ;; Our own announcement.
             (= :page (:part event))
             (assoc :announced (:value event)))
           page (select-keys state [:number :size])]
       [state
        (cond-> (assoc-in (waiting grid-id)
                          [:wait-where :data-grid/page-size-changed]
                          {:grid/id grid-id})
          (not= page announced)
          (assoc :request #{(view/part-changed grid-id :page page
                                               (if announced #{:page} #{})
                                               (params config page))}))]))))

(defn- button-ops
  "Make a button lead to page `number`, or to none if it is nil. It is not
  `disabled`, because that would take the focus away from someone who presses it
  with the keyboard."
  [grid-id class number]
  [(view/set-attribute grid-id class "aria-disabled" (nil? number))
   (if number
     (view/set-attribute grid-id class "pavlov-on-click" view/message-type)
     {:selector (view/selector grid-id class)
      :kind :call
      :member "removeAttribute"
      :args ["pavlov-on-click"]})
   (view/set-attribute grid-id class "pavlov-send"
                       (view/message {:type :data-grid/page-requested
                                      :grid/id grid-id
                                      :value (or number 1)}))])

(defn- pager-ops
  [grid-id {:keys [number size more?] :as pager}]
  (let [last-page (last-page pager)
        next? (if last-page (< number last-page) more?)]
    (concat
     (button-ops grid-id "data-grid__first-page" (when (< 1 number) 1))
     (button-ops grid-id "data-grid__previous-page" (when (< 1 number) (dec number)))
     (button-ops grid-id "data-grid__next-page" (when next? (inc number)))
     (button-ops grid-id "data-grid__last-page"
                 (when (and last-page (< number last-page)) last-page))
     [(view/set-property grid-id "data-grid__page-number" "value" (str number))
      (view/set-property grid-id "data-grid__page-count" "textContent"
                         (if last-page
                           (str "of " (view/grouped-digits last-page))
                           ""))
      (view/set-property grid-id "data-grid__page-size" "value" (str size))])))

(defn- make-controls-bthread
  "Draw the pager. It shows the page that was asked for, so that the buttons
  answer at once, and not when the rows arrive."
  [grid-id]
  (b/step
   (fn [state event]
     (let [{:keys [pager drawn connected?] :as state}
           (cond-> (or state {:pager nil :drawn nil :connected? false})
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (= :page (:part event))
             (update :pager merge (:value event) {:more? false})

             (or (view/affects? event #{:rows})
                 (= :data-grid/view-restored (:type event)))
             (update :pager merge {:total nil :more? false})

             (= :data-grid/total-changed (:type event))
             (assoc-in [:pager :total] (:total event))

             (= :data-grid/page-shown (:type event))
             (assoc-in [:pager :more?] (:more? event))

             ;; The page may not change, for a number past the last page. Its box
             ;; must still show the page that it is.
             (= :data-grid/page-requested (:type event))
             (assoc :drawn nil)

             ;; Our own request, so the browser has the pager as it is now.
             (= :pavlov.web.server/send-event (:type event))
             (as-> state (assoc state :drawn (:pager state))))]
       [state
        (cond-> (-> (waiting grid-id)
                    (assoc :wait-on #{:pavlov.web.server/connected})
                    (assoc-in [:wait-where :data-grid/page-shown] {:grid/id grid-id}))
          (and connected? pager (not= pager drawn))
          (assoc :request #{(view/send-ops (pager-ops grid-id pager))}))]))))

(defn- make-bthreads
  [grid-id config]
  {:page (make-page-bthread grid-id config)
   :page-controls (make-controls-bthread grid-id)})

(defn- controls
  "Hiccup for the pager. `pager-ops` fills it in."
  [grid-id config]
  (let [button (fn [class label text]
                 [:button {:type "button"
                           :class ["data-grid__button" class]
                           :aria-disabled "true"
                           :aria-label label}
                  text])]
    [:nav {:class "data-grid__pager" :aria-label "Pages"}
     (button "data-grid__first-page" "First page" "«")
     (button "data-grid__previous-page" "Previous page" "‹")
     [:label "Page "
      [:input {:class "data-grid__page-number"
               :type "number"
               :min 1
               :value 1
               :autocomplete "off"
               :pavlov-on-change view/message-type
               :pavlov-send (view/message {:type :data-grid/page-requested
                                           :grid/id grid-id})}]]
     [:span {:class "data-grid__page-count"}]
     (button "data-grid__next-page" "Next page" "›")
     (button "data-grid__last-page" "Last page" "»")
     [:label "Rows "
      [:select {:class "data-grid__page-size"
                :autocomplete "off"
                :pavlov-on-change view/message-type
                :pavlov-send (view/message {:type :data-grid/page-size-changed
                                            :grid/id grid-id})}
       (for [size (page-sizes config)]
         [:option {:value size :selected (= size (:page-size config))} size])]]]))

(defn- limit-to-page
  [query {:keys [number size]} _config]
  (assoc query :limit size :offset (* (dec number) size)))

(def feature
  {:id :paging
   :config config-entries
   :client-events client-events
   :bthreads make-bthreads
   :sql {:page limit-to-page}
   :controls controls})
