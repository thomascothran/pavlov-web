(ns pavlov-data-grid.client.resize-column-test
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.resize-column :as resize-column]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- press
  "Press the edge of the last of `columns`, as `[column px]`, at 300."
  [& columns]
  {:type :data-grid.client/edge-pressed
   :grid/id "g"
   :column (first (last columns))
   :columns (mapv (fn [[column width]] {:column column :width width}) columns)
   :x 300})
(defn- move [x] {:type :data-grid.client/edge-moved :x x})
(def ^:private release {:type :data-grid.client/edge-released})
(def ^:private cancel {:type :data-grid.client/edge-cancelled})
(defn- reset [column]
  {:type :data-grid.client/width-reset :grid/id "g" :column column})

(defn- run
  "What the attributes are in the end, by selector."
  [& events]
  (let [!page (atom {})
        program (bp/make-program!
                 {:resize-column (resize-column/make-resize-column-bthread)}
                 {:subscribers
                  {:seen (fn [event _program]
                           (doseq [{:keys [selector member args]} (:ops event)]
                             (if (= "setAttribute" member)
                               (swap! !page assoc selector (second args))
                               (swap! !page dissoc selector))))}})]
    (doseq [event events]
      (bp/submit-event! program event))
    @(bp/stop! program)
    @!page))

(def ^:private frame "[data-grid-id=\"g\"] .data-grid__frame")

(deftest an-edge-follows-the-pointer
  (testing "and those to the left keep their widths, so that it stays under it"
    (is (= {"html" "" frame "--dg-width-a: 100px; --dg-width-b: 180px"}
           (run (press ["a" 100] ["b" 200]) (move 310) (move 280))))
    (is (= {frame "--dg-width-a: 100px; --dg-width-b: 180px"}
           (run (press ["a" 100] ["b" 200]) (move 310) (move 280) release (move 500)))))
  (testing "but no column gets too narrow to find again"
    (is (= {frame "--dg-width-a: 56px"} (run (press ["a" 100]) (move 0) release))))
  (testing "a press alone changes nothing"
    (is (= {frame ""} (run (press ["a" 100]) release)))))

(deftest widths-last
  (is (= {frame "--dg-width-a: 110px; --dg-width-b: 150px"}
         (run (press ["a" 100]) (move 310) release
              (press ["a" 110] ["b" 200]) (move 250) release)))
  (testing "a cancelled drag brings back the ones before it"
    (is (= {frame "--dg-width-a: 110px"}
           (run (press ["a" 100]) (move 310) release
                (press ["a" 110] ["b" 200]) (move 250) cancel))))
  (testing "a new press after a release that was missed goes on from there"
    (is (= {frame "--dg-width-a: 130px"}
           (run (press ["a" 100]) (move 310) (press ["a" 110]) (move 320) release))))
  (testing "until the column has its automatic width again"
    (is (= {frame "--dg-width-a: 100px"}
           (run (press ["a" 100] ["b" 200]) (move 310) release (reset "b"))))
    (is (= {frame ""} (run (reset "a")))))
  (testing "each grid has its own"
    (is (= {frame "--dg-width-a: 110px"
            "[data-grid-id=\"h\"] .data-grid__frame" "--dg-width-a: 90px"}
           (run (press ["a" 100]) (move 310) release
                (assoc (press ["a" 100]) :grid/id "h") (move 290) release)))))
