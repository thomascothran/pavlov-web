(ns pavlov-data-grid.client.drag-column-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.drag-column :as drag-column]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- item [column left top]
  {:column column :left left :right (+ left 60) :top top :bottom (+ top 20)})

(def ^:private zone
  "Two chips on a line, and one below."
  {:grid/id "g" :left 0 :top 0 :right 300 :bottom 60
   :accepts "region status day node"
   :pavlov-send "{:type :dropped}"
   :items [(item "status" 100 5) (item "day" 170 5) (item "node" 100 35)]})

(defn- press [column & {:as more}]
  (merge {:type :data-grid.client/pointer-pressed
          :grid/id "g" :column column :label (str/capitalize column) :x 50 :y 100}
         more))
(defn- move [x y zone]
  {:type :data-grid.client/pointer-moved :x x :y y :zone zone})
(defn- release [x y zone]
  (assoc (move x y zone) :type :data-grid.client/pointer-released))
(def ^:private cancel {:type :data-grid.client/pointer-cancelled})

(defn- run
  "What is sent, and what the DOM ops have set. What they removed is not there."
  [events]
  (let [!sent (atom [])
        !page (atom {})
        program
        (bp/make-program!
         {:drag-column (drag-column/make-drag-column-bthread)}
         {:subscribers
          {:seen (fn [event _program]
                   (when (= :data-grid.client/message (:type event))
                     (swap! !sent conj [(:pavlov-send event)
                                        (:data-grid.client/dropped event)]))
                   (doseq [{:keys [member args value]} (:ops event)]
                     (case member
                       "setAttribute" (when-not (= "style" (first args))
                                        (swap! !page assoc (first args) (second args)))
                       "removeAttribute" (swap! !page dissoc (first args))
                       (swap! !page assoc member value))
                     (when (str/includes? (str (second args)) "--dg-drop-x")
                       (swap! !page assoc :marker (second args)))))}})]
    (doseq [event events]
      (bp/submit-event! program event))
    @(bp/stop! program)
    {:sent @!sent :page @!page}))

(defn- before
  "The column that one is dropped before."
  [x y]
  (let [[[_ dropped] :as sent]
        (:sent (run [(press "region") (move x y zone) (release x y zone)]))]
    (is (= 1 (count sent)))
    (is (= "region" (:column dropped)))
    (:before dropped)))

(deftest a-column-is-dropped-at-the-pointer
  (is (= [["{:type :dropped}" {:column "region" :before "day"}]]
         (:sent (run [(press "region") (move 40 80 nil) (move 150 10 zone)
                      (release 150 10 zone)]))))
  (testing "before the item that the pointer is on the first half of"
    (is (= ["status" "status" "day" "day" "node"]
           (map #(before % 10) [20 129 131 199 201]))))
  (testing "on the line of the pointer, also above the first and below the last"
    (is (= "day" (before 150 1)))
    (is (= ["node" nil] [(before 110 40) (before 250 59)])))
  (testing "in a place that is empty"
    (is (= [["{:type :dropped}" {:column "region" :before nil}]]
           (:sent (run [(press "region") (release 1 1 (assoc zone :items []))
                        (press "region") (move 9 9 (assoc zone :items []))
                        (release 9 9 (assoc zone :items []))]))))))

(deftest nothing-is-sent
  (doseq [[why events]
          {"a click" [(press "region") (move 52 101 zone) (release 52 101 zone)]
           "outside" [(press "region") (move 90 90 zone) (release 90 90 nil)]
           "not accepted" [(press "total") (move 90 9 zone) (release 90 9 zone)]
           "in another grid" [(press "region" :grid/id "h") (move 90 9 zone)
                              (release 90 9 zone)]
           "cancelled" [(press "region") (move 90 9 zone) cancel (release 90 9 zone)]
           "cancelled before it began" [(press "region") cancel (move 90 9 zone)
                                        (release 90 9 zone)]
           "without a press" [(move 90 9 zone) (release 90 9 zone)]}]
    (is (= [] (:sent (run events))) why)))

(deftest the-page-shows-the-drag
  (let [page #(:page (run %))
        start [(press "region") (move 90 90 nil)]]
    (is (= {} (page [(press "region") (move 52 101 zone)])))
    (is (= {"data-grid-dragging" "" "data-dragged" "" "data-drop" "ready"
            "textContent" "Region" "hidden" false}
           (page start)))
    (testing "with a marker between the items"
      (let [shown (page (conj start (move 150 10 zone)))]
        (is (= "over" (shown "data-drop")))
        (is (= "--dg-drop-x: 165px; --dg-drop-y: 5px; --dg-drop-height: 20px"
               (:marker shown))))
      (is (= "--dg-drop-x: 97px; --dg-drop-y: 5px; --dg-drop-height: 20px"
             (:marker (page (conj start (move 10 10 zone))))))
      (is (= "--dg-drop-x: 163px; --dg-drop-y: 35px; --dg-drop-height: 20px"
             (:marker (page (conj start (move 250 45 zone)))))))
    (testing "which stays within the place, also where items go up to its edges"
      (let [zone (assoc zone :right 160 :items [(item "status" 0 5) (item "day" 100 5)])]
        (is (= [2 158]
               (for [x [1 159]]
                 (->> (page (conj start (move x 9 zone)))
                      :marker
                      (re-find #"drop-x: (\d+)")
                      second
                      parse-long))))))
    (is (= "ready" ((page (conj start (move 9 9 zone) (move 9 90 nil))) "data-drop")))
    (testing "until it ends"
      (doseq [end [(release 9 9 zone) (release 9 90 nil) cancel]]
        (is (= {"textContent" "Region" "hidden" true}
               (dissoc (page (conj start (move 9 9 zone) end)) :marker)))))
    (testing "and then there can be another"
      (is (= 2 (count (:sent (run (concat start [(release 9 9 zone)]
                                          start [(release 9 9 zone)])))))))))
