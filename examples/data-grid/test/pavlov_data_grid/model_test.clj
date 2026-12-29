(ns pavlov-data-grid.model-test
  "Try every order in which clicks and answers can come."
  (:require [clojure.test :refer [deftest is]]
            [pavlov-data-grid.features.counting :as counting]
            [pavlov-data-grid.features.paging :as paging]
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
