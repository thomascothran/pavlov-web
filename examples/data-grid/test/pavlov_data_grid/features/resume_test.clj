(ns pavlov-data-grid.features.resume-test
  "Restoring a view in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.resume :as resume]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- seen-after
  "What the program does after `events`, with a query that waits to be allowed."
  [events]
  (let [!seen (atom [])
        program (bp/make-program!
                 (assoc ((:bthreads resume/feature) :g {})
                        :query (b/scenario [{:request #{{:type :data-grid/query-requested
                                                         :grid/id :g}}}]))
                 {:subscribers
                  {:seen (fn [{:keys [type params event]} _program]
                           (case type
                             :data-grid/view-restored
                             (swap! !seen conj [:restored params])

                             :pavlov.web.server/send-event
                             (swap! !seen conj [:sent (:type event) (:params event)])

                             :data-grid/query-requested
                             (swap! !seen conj [:query])

                             nil))}})]
    (doseq [event events]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    @!seen))

(defn- part [part-name & params]
  (view/part-changed :g part-name nil #{} (vec params)))

(defn- resume [params]
  {:type :data-grid/resume-requested :params params})

(deftest a-grid-waits-for-the-browsers-view
  (is (= [] (seen-after [(part :page)])))
  (is (= [[:restored [["page" "2"]]] [:query]]
         (seen-after [(part :page ["page" "2"]) (resume [["page" "2"]])])))
  (testing "but not for another grid's"
    (is (= [] (seen-after [(assoc (resume []) :grid/id :other)]))))
  (testing "and takes any view, because it would wait for ever"
    (doseq [params [nil "x" 7 {:a 1} [1 ["page"] ["page" 2] ["a" "b" "c"] {}]]]
      (is (= [[:restored []] [:query]] (seen-after [(resume params)]))))
    (is (= [[:restored [["page" "2"]]] [:query]]
           (seen-after [(part :page ["page" "2"]) (resume [7 ["page" "2"]])])))))

(deftest the-browser-hears-of-a-new-view
  (let [sent (fn [& events] (filter #(= :sent (first %)) (seen-after events)))
        confirmed (fn [& params] [:sent :data-grid.client/view-confirmed (vec params)])]
    (testing "and not of one that it has"
      (is (empty? (sent (part :page) (resume []))))
      (is (empty? (sent (part :page ["page" "2"])
                        (part :sort ["sort" "a.asc"])
                        (resume [["sort" "a.asc"] ["page" "2"]])))))
    (testing "with each change"
      (is (= [(confirmed ["page" "2"])
              (confirmed ["page" "2"] ["sort" "b.asc"] ["sort" "a.asc"])
              (confirmed ["sort" "b.asc"] ["sort" "a.asc"])]
             (sent (resume [])
                   (part :page ["page" "2"])
                   (part :sort ["sort" "b.asc"] ["sort" "a.asc"])
                   (part :page)))))
    (testing "also when only the order of two texts changes"
      (is (= 2 (count (sent (resume [])
                            (part :sort ["sort" "b.asc"] ["sort" "a.asc"])
                            (part :sort ["sort" "a.asc"] ["sort" "b.asc"]))))))
    (testing "but nothing of a part that links do not have"
      (is (empty? (sent (resume []) (view/part-changed :g :conditions {} #{:rows})))))))
