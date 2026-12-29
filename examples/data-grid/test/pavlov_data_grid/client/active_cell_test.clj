(ns pavlov-data-grid.client.active-cell-test
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.active-cell :as active-cell]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private columns ["a" "b" "c" "d"])

(defn- press
  "Press a key with the active cell in a row of ten and a column."
  [key row column & {:as more}]
  (merge {:type :data-grid.client/key-pressed
          :grid/id "g" :key key :control? false :in-rows? true
          :row row :rows 10 :column column :columns columns :stops columns}
         more))

(defn- replaced [places row column & {:as more}]
  (merge {:type :data-grid.client/cells-replaced
          :grid/id "g" :places places :row row :column column :focus? true}
         more))

(def ^:private focused {:type :data-grid.client/cell-focused :grid/id "g"})

(defn- run
  "What the bthread requests after some events. A place is `[row column]`."
  [& events]
  (let [!seen (atom [])
        program (bp/make-program!
                 {:active-cell (active-cell/make-active-cell-bthread)}
                 {:subscribers
                  {:seen (fn [{:keys [type row column] :as event} _program]
                           (case type
                             :data-grid.client/cell-requested
                             (swap! !seen conj [row column])
                             :data-grid.client/cell-entered
                             (swap! !seen conj :entered)
                             :data-grid.client/message
                             (swap! !seen conj (:pavlov-send event))
                             nil))}})]
    (doseq [event events]
      (bp/submit-event! program event))
    @(bp/stop! program)
    @!seen))

(deftest keys-move-the-active-cell
  (is (= [[4 "b"] [6 "b"] [5 "a"] [5 "c"] [5 "a"] [5 "d"]]
         (run (press "ArrowUp" 5 "b") (press "ArrowDown" 5 "b")
              (press "ArrowLeft" 5 "b") (press "ArrowRight" 5 "b")
              (press "Home" 5 "b") (press "End" 5 "b"))))
  (testing "with Control to the corners"
    (is (= [[0 "a"] [9 "d"]]
           (run (press "Home" 5 "b" :control? true) (press "End" 5 "b" :control? true)))))
  (testing "but not over the edge"
    (is (= [[0 "a"] [0 "a"]] (run (press "ArrowUp" 0 "a") (press "ArrowLeft" 0 "a"))))
    (is (= [[9 "d"] [9 "d"]] (run (press "ArrowDown" 9 "d") (press "ArrowRight" 9 "d")))))
  (testing "Escape leads back to the cell, and Enter into it"
    (is (= [[1 "b"] :entered] (run (press "Escape" 1 "b") (press "Enter" 1 "b"))))))

(deftest a-row-with-fewer-cells-does-not-lose-the-column
  ;; Row 5 is a group, with its label in "a" and one aggregate in "d".
  (let [stops ["a" "d"]]
    (is (= [[5 "c"] [6 "c"]]
           (run (press "ArrowDown" 4 "c") (press "ArrowDown" 5 "a" :stops stops))))
    (testing "but a step to the side counts from the cell"
      (is (= [[5 "c"] [5 "d"] [6 "d"]]
             (run (press "ArrowDown" 4 "c")
                  (press "ArrowRight" 5 "a" :stops stops)
                  (press "ArrowDown" 5 "d" :stops stops)))))
    (testing "and so does a click"
      (is (= [[5 "c"] [6 "a"]]
             (run (press "ArrowDown" 4 "c") focused (press "ArrowDown" 5 "a" :stops stops)))))
    (testing "and the column may be hidden by then"
      (is (= [[5 "c"] [6 "a"]]
             (run (press "ArrowDown" 4 "c")
                  (press "ArrowDown" 5 "a" :stops stops :columns ["a" "b" "d"])))))
    (testing "and each grid has its own"
      (is (= [[5 "c"] [6 "a"]]
             (run (press "ArrowDown" 4 "c") (press "ArrowDown" 5 "a" :grid/id "h")))))))

(deftest the-keys-for-pages
  (testing "do what the buttons do, and then the page starts at its first row"
    (is (= ["next" [2 "c"]]
           (run (press "PageDown" 7 "c" :pavlov-send "next") (replaced [2 3 4] 5 "c")))))
  (testing "in the column that the user came from"
    (is (= [[5 "c"] "next" [2 "c"]]
           (run (press "ArrowDown" 4 "c")
                (press "PageDown" 5 "a" :stops ["a"] :pavlov-send "next")
                (replaced [2 3 4] 3 "a")))))
  (testing "there may be no such page"
    (is (= [] (run (press "PageDown" 7 "c" :pavlov-send nil))))))

(deftest rows-that-are-replaced
  (testing "for another reason keep the place"
    (is (= [[3 "b"]] (run (replaced [2 3 4] 1 "b")))))
  (testing "or have the nearest if there are fewer"
    (is (= [[4 "b"]] (run (replaced [2 3 4] 7 "b")))))
  (testing "and without any, the headings have the active cell"
    (is (= [[0 "b"]] (run (replaced [] 7 "b")))))
  (testing "a page starts at its first row only once, and not if the user has left the rows"
    (is (= ["next" [2 "c"] [4 "c"]]
           (run (press "PageDown" 7 "c" :pavlov-send "next")
                (replaced [2 3 4] 5 "c") (replaced [2 3 4] 2 "c"))))
    (is (= ["next" [4 "c"]]
           (run (press "PageDown" 7 "c" :pavlov-send "next") focused
                (replaced [2 3 4] 2 "c"))))
    (is (= ["next" [4 "c"]]
           (run (press "PageDown" 0 "c" :pavlov-send "next" :in-rows? false)
                (replaced [2 3 4] 2 "c"))))))
