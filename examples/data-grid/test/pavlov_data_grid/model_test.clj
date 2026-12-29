(ns pavlov-data-grid.model-test
  "Try every order in which clicks and answers can come."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [pavlov-data-grid.features.counting :as counting]
            [pavlov-data-grid.features.filtering :as filtering]
            [pavlov-data-grid.features.grouping :as grouping]
            [pavlov-data-grid.features.open-groups :as open-groups]
            [pavlov-data-grid.features.paging :as paging]
            [pavlov-data-grid.features.resume :as resume]
            [pavlov-data-grid.features.sorting :as sorting]
            [pavlov-data-grid.grid :as grid]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.model.check :as check]))

(def ^:private searching
  "A feature that only the test has. It changes which rows match, so a click on it
  changes two parts: its own, and the page."
  {:id :searching
   :bthreads
   (fn [grid-id _config]
     {:searching
      (b/scenario
       [{:wait-where {:data-grid/search-clicked {:grid/id grid-id}}}
        (fn [_]
          {:bid {:request #{(view/part-changed grid-id :search "x" #{:rows})}}
           :next-step :first})])})})

(defn- from-outside
  "Events from the browser and the database wait until the program has nothing
  else to do."
  [bthread]
  (b/with-priority bp/external-priority bthread))

(defn- make-answers-bthread
  "Answer each query, well or badly, at any time. An answer comes even if a newer
  query has been asked, because a cancel can be too late."
  []
  (b/step
   (fn [_state event]
     [nil (cond-> {:wait-on #{:data-grid/query-requested}}
            (= :data-grid/query-requested (:type event))
            (assoc :bthreads
                   (let [{:keys [purpose] id :request/id} event
                         answer (select-keys event [:grid/id :purpose :request/id])]
                     {[:answer purpose id]
                      (from-outside
                       (b/scenario
                        [{:request
                          #{(assoc answer :type :data-grid/query-failed :reason :error)
                            (if (= :rows purpose)
                              (assoc answer
                                     :type :data-grid/rows-loaded
                                     :rows [{:id id}]
                                     :more? true)
                              (assoc answer
                                     :type :data-grid/count-loaded
                                     :total 500))}}]))})))])))

(defn- body-ops
  [event]
  (filter #(= "innerHTML" (:member %)) (get-in event [:event :ops])))

(defn- make-no-old-rows-bthread
  "Rows from an old query must never be drawn after a newer one."
  []
  (b/step
   (fn [latest event]
     (let [latest (if (= :data-grid/query-requested (:type event))
                    (:request/id event)
                    latest)]
       [latest
        (cond-> {:wait-on #{:pavlov.web.server/send-event}
                 :wait-where {:data-grid/query-requested {:purpose :rows}}}
          (some #(not (re-find (re-pattern (str ">" latest "<")) (:value %)))
                (body-ops event))
          (assoc :request #{{:type ::old-rows :invariant-violated true}}))]))))

(def ^:private outside-events
  #{:pavlov.web.server/connected
    :data-grid/search-clicked :data-grid/page-requested :data-grid/retry-requested
    :data-grid/filter-changed :data-grid/sort-clicked :data-grid/resume-requested
    :data-grid/rows-loaded :data-grid/count-loaded :data-grid/query-failed})

(defn- make-one-query-bthread
  "One click must cause no more than one query for rows, with all of its parts."
  []
  (b/step
   (fn [queries event]
     (let [queries (cond
                     (contains? outside-events (:type event)) 0
                     (= :data-grid/query-requested (:type event)) (inc (or queries 0))
                     :else queries)]
       [queries
        (cond-> {:wait-on outside-events
                 :wait-where {:data-grid/query-requested {:purpose :rows}}}
          (< 1 (or queries 0))
          (assoc :request #{{:type ::two-queries :invariant-violated true}}))]))))

(defn- make-never-stuck-bthread
  "A grid that is loading must stop. This is hot, which means that the program may
  not end here."
  []
  (b/scenario
   [{:wait-where {:data-grid/query-requested {:purpose :rows}}}
    (fn [_]
      {:bid {:wait-on #{:data-grid/page-shown :data-grid/page-failed}
             :hot true}
       :next-step :first})]))

(defn- check
  []
  (check/check
   {:bthreads
    (#'grid/make-bthreads :g {:config {:columns [{:id :id}]
                                       :page-size 50
                                       :page-sizes []
                                       :count :exact}
                              :features [searching counting/feature paging/feature]})
    :environment-bthreads
    (merge
     {:answers (make-answers-bthread)
      :end {:request #{{:type :end :terminal true}} :priority ##-Inf}}
     (into {}
           (for [event [{:type :data-grid/page-requested :value 3}
                        {:type :data-grid/search-clicked}
                        {:type :data-grid/retry-requested}]]
             [(:type event)
              (from-outside
               (b/scenario [{:wait-on #{:pavlov.web.server/connected}}
                            {:request #{(assoc event :grid/id :g)}}]))]))
     {:connect (from-outside
                (b/scenario [{:request #{{:type :pavlov.web.server/connected}}}]))})
    :safety-bthreads
    {:no-old-rows (make-no-old-rows-bthread)
     :one-query (make-one-query-bthread)
     :never-stuck (make-never-stuck-bthread)}
    :possible #{:data-grid/page-shown :data-grid/page-failed
                :data-grid/total-changed}
    :max-nodes 200000}))

(deftest late-answers-and-several-parts
  (is (nil? (check))))

(defn- make-nothing-before-the-view-bthread
  "No query may come before the view, and the first one must be for all of it."
  []
  (b/scenario
   [{:wait-where {:data-grid/query-requested {:purpose :rows}}}
    (fn [{{:keys [parts]} :event}]
      {:bid (if (= {:filters {:name [:contains "x"]}
                    :sort [[:id :desc]]
                    :page {:number 3 :size 50}}
                   parts)
              {:wait-on #{::never}}
              {:request #{{:type ::not-the-view :parts parts
                           :invariant-violated true}}})})]))

(defn- make-confirmed-view-bthread
  "The browser must hear only of whole views: the one that it asked for with a
  change, and not one in which only some features have reacted."
  []
  (b/step
   (fn [parts event]
     (let [parts (cond-> (or parts {})
                   (:part event) (assoc (:part event) (:params event)))
           confirmed (get-in event [:event :params])]
       [parts
        (cond-> {:wait-on #{:pavlov.web.server/send-event}
                 :wait-where {:data-grid/part-changed {:grid/id :g}}}
          (and confirmed
               (not= (set confirmed) (set (mapcat val parts))))
          (assoc :request #{{:type ::part-of-a-view :invariant-violated true}})

          ;; A filter leads to the first page, so these are never together after
          ;; the filter has changed.
          (and (some #{["filter.name.contains" "y"]} confirmed)
               (some #{["page" "3"]} confirmed))
          (assoc :request #{{:type ::old-page :invariant-violated true}}))]))))

(defn- check-restoring
  []
  (check/check
   {:bthreads
    (#'grid/make-bthreads :g {:config {:columns [{:id :id :type :integer :sort? true}
                                                 {:id :name :type :text
                                                  :filter #{:contains}}]
                                       :sort []
                                       :page-size 50
                                       :page-sizes []}
                              :features [resume/feature sorting/feature
                                         filtering/feature paging/feature]})
    :environment-bthreads
    {:answers (make-answers-bthread)
     :end {:request #{{:type :end :terminal true}} :priority ##-Inf}
     :browser (from-outside
               (b/scenario
                [{:request #{{:type :pavlov.web.server/connected}}}
                 {:request #{{:type :data-grid/resume-requested
                              :grid/id :g
                              :params [["filter.name.contains" "x"]
                                       ["sort" "id.desc"]
                                       ["page" "3"]]}}}
                 {:request #{{:type :data-grid/filter-changed
                              :grid/id :g :column :name :field :from :value "y"}}}
                 {:request #{{:type :data-grid/sort-clicked :grid/id :g :column :id}}}]))}
    :safety-bthreads
    {:the-view-first (make-nothing-before-the-view-bthread)
     :whole-views (make-confirmed-view-bthread)
     :no-old-rows (make-no-old-rows-bthread)
     :one-query (make-one-query-bthread)
     :never-stuck (make-never-stuck-bthread)}
    :possible #{:data-grid/page-shown}
    :max-nodes 200000}))

(deftest a-view-is-restored-as-a-whole
  (is (nil? (check-restoring))))

;; Groups

(defn- row-mark
  "What the rows of a group have in them. It says which group and which query."
  [group request-id]
  (str "group " group " query " request-id ";"))

(defn- count-mark
  "The same for groups in a group, whose address is in the HTML anyway. The values stay the
  same, so that the grid can find them again on a new page."
  [request-id]
  (+ 1000 request-id))

(defn- make-group-answers-bthread
  "Answer each query for two groups, or for the rows in one."
  []
  (b/step
   (fn [_state event]
     [nil (cond-> {:wait-on #{:data-grid/query-requested}}
            (= :data-grid/query-requested (:type event))
            (assoc :bthreads
                   (let [{:keys [purpose group parts] id :request/id} event
                         answer (select-keys event [:grid/id :purpose :group :request/id])
                         group-by (first (get-in parts [:grouping :columns]))]
                     {[:answer purpose group id]
                      (from-outside
                       (b/scenario
                        [{:request
                          (cond-> #{(assoc answer
                                           :type :data-grid/rows-loaded
                                           :group-by group-by
                                           :rows (if group-by
                                                   (for [value ["a" "b"]]
                                                     {:value value :count (count-mark id)})
                                                   [{:region (row-mark group id)}])
                                           :more? false)}
                            (= :group purpose)
                            (conj (assoc answer :type :data-grid/query-failed
                                         :reason :error)))}]))})))])))

(defn- open-queries
  "The last query of each open group after an event, by address."
  [open {:keys [type purpose group] id :request/id}]
  (let [inside? (fn [address] (= group (take (count group) address)))
        close (fn [open] (into {} (remove (comp inside? key)) open))]
    (case type
      :data-grid/query-requested (if (= :rows purpose) {} (assoc open group id))
      (:data-grid/group-opened :data-grid/group-closed) (close open)
      (or open {}))))

(def ^:private changes-of-groups
  {:data-grid/query-requested {:grid/id :g}
   :data-grid/group-opened {:grid/id :g}
   :data-grid/group-closed {:grid/id :g}})

(defn- make-right-groups-bthread
  "What is drawn in a group must be the answer to the last query for it, and the group
  and those around it must be open on the page that is there."
  []
  (b/step
   (fn [open event]
     (let [open (open-queries open event)
           drawn (for [{:keys [value selector]} (body-ops event)
                       :let [[_ address] (re-find #"group-body\[data-group=\"([0-9.]+)" selector)]
                       :when (and address (seq value))]
                   [address value])
           right? (fn [[address html]]
                    (let [group (mapv parse-long (str/split address #"\."))]
                      (when-let [id (get open group)]
                        (or (str/includes? html (row-mark group id))
                            (and (str/includes? html (str "data-group=\"" address "."))
                                 (str/includes? html (view/grouped-digits
                                                      (count-mark id))))))))]
       [open
        (cond-> {:wait-on #{:pavlov.web.server/send-event}
                 :wait-where changes-of-groups}
          (not-every? right? drawn)
          (assoc :request #{{:type ::wrong-group :invariant-violated true}}))]))))

(defn- make-limit-bthread
  "When the grid waits for the user or the database, no more than two groups are open."
  []
  (b/step
   (fn [open event]
     (let [open (open-queries open event)]
       [open
        (cond-> {:wait-on #{:data-grid/rows-loaded :data-grid/query-failed :end}
                 :wait-where changes-of-groups}
          (and (contains? #{:data-grid/rows-loaded :data-grid/query-failed :end}
                          (:type event))
               (< 2 (count open)))
          (assoc :request #{{:type ::too-many :invariant-violated true}}))]))))

(defn- check-groups
  "Try `clicks` in any order, but those within one vector in theirs."
  [clicks]
  (check/check
   {:bthreads
    (#'grid/make-bthreads :g {:config {:columns [{:id :region :label "Region" :type :text
                                                  :group? true}
                                                 {:id :status :label "Status" :type :text
                                                  :group? true}]
                                       :page-size 50
                                       :group-page-size 50
                                       :max-group-depth 2
                                       :max-open-groups 2}
                              :features [searching grouping/feature open-groups/feature]})
    :environment-bthreads
    (into {:answers (make-group-answers-bthread)
           :end {:request #{{:type :end :terminal true}} :priority ##-Inf}
           :start (from-outside
                   (b/scenario
                    [{:request #{{:type :data-grid/grouping-added :grid/id :g
                                  :column :region}}}
                     {:request #{{:type :data-grid/grouping-added :grid/id :g
                                  :column :status}}}
                     {:request #{{:type :pavlov.web.server/connected}}}]))}
          (map-indexed
           (fn [i events]
             [[:user i]
              (from-outside
               (b/scenario (into [{:wait-where {:data-grid/page-shown {:grid/id :g}}}]
                                 (map (fn [event]
                                        {:request #{(assoc event :grid/id :g)}}))
                                 events)))]))
          clicks)
    :safety-bthreads
    {:right-groups (make-right-groups-bthread)
     :limit (make-limit-bthread)
     :one-query (make-one-query-bthread)
     :never-stuck (make-never-stuck-bthread)}
    :possible #{:data-grid/page-shown}
    :max-nodes 200000}))

(def ^:private open-outer {:type :data-grid/group-opened :group [1 0]})
(def ^:private open-inner {:type :data-grid/group-opened :group [1 0 0]})
(def ^:private close-outer {:type :data-grid/group-closed :group [1 0]})

(deftest a-group-shows-only-its-own-rows
  (doseq [clicks [;; opening and closing again and again
                  [[open-outer close-outer open-outer]]
                  ;; a group in a group, while the outer one closes or loads again
                  [[open-outer open-inner] [close-outer]]
                  [[open-outer open-inner open-outer]]
                  ;; another page of a group
                  [[open-outer open-inner (assoc open-outer :page 2)]]
                  [[open-outer open-inner (assoc open-inner :page 2) close-outer]]
                  ;; more groups than may be open
                  [[open-outer open-inner {:type :data-grid/group-opened :group [1 1]}]]
                  [[open-outer {:type :data-grid/group-opened :group [1 1]} open-inner]]
                  ;; new rows
                  [[open-outer open-inner] [{:type :data-grid/search-clicked}]]
                  [[open-outer {:type :data-grid/group-focused :group [1 0]}]]]]
    (is (nil? (check-groups clicks)) (pr-str clicks))))
