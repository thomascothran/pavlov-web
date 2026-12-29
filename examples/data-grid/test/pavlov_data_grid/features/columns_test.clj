(ns pavlov-data-grid.features.columns-test
  "The columns in a program with no other feature, and no core."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.columns :as columns]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private config
  {:columns [{:id :a :label "A"} {:id :b :label "B"} {:id :c :label "C" :hidden? true}
             {:id :d :label "D"}]})

(defn- run
  "The `:parts` that are announced after `events`, as `[value affects params]`, and the
  `:draws`, each of them the ops that are sent to the browser at once."
  [events]
  (let [!seen (atom {:parts [] :draws []})
        program (bp/make-program!
                 ((:bthreads columns/feature) :g config)
                 {:subscribers
                  {:seen (fn [event _program]
                           (case (:type event)
                             :data-grid/part-changed
                             (swap! !seen update :parts conj
                                    ((juxt :value :affects :params) event))
                             :pavlov.web.server/send-event
                             (swap! !seen update :draws conj (get-in event [:event :ops]))
                             nil))}})]
    (doseq [event events]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    @!seen))

(defn- shown-after [& events]
  (map first (rest (:parts (run events)))))

(defn- move [column before]
  {:type :data-grid/column-moved :column column :before before})
(defn- shift [column by]
  {:type :data-grid/column-shifted :column column :by by})
(defn- hide [column] {:type :data-grid/column-hidden :column column})
(defn- show [column] {:type :data-grid/column-shown :column column})
(defn- restore [& texts]
  {:type :data-grid/view-restored :params (mapv #(vector "columns" %) texts)})
(def ^:private connect {:type :pavlov.web.server/connected})

(deftest the-order-and-what-shows
  (testing "it begins as the config says, which a link need not"
    (is (= [[[:a :b :d] #{} []]] (:parts (run [])))))
  (testing "a column is dropped before another, or last"
    (is (= [[:d :a :b] [:a :b :d] [:b :d :a]]
           (shown-after (move :d :a) (move :d nil) (move :a nil)))))
  (testing "dropped where it is, it stays"
    (is (= [] (shown-after (move :a :a) (move :a :b) (move :d nil)))))
  (testing "one place at a time, past those that are hidden, and not past the ends"
    (is (= [[:a :d :b]] (shown-after (shift :b 1))))
    (is (= [[:a :d :b] [:a :b :d] [:b :a :d]]
           (shown-after (shift :b 1) (shift :b 1) (shift :b -1) (shift :b -1)
                        (shift :b -1))))
    (is (= [[:a :d :b] [:d :a :b]] (shown-after (shift :d -1) (shift :d -1))))
    (testing "and a hidden one goes nowhere"
      (is (= [] (shown-after (shift :c 1)))))))

(deftest hiding-and-showing
  (testing "a column comes back where it was"
    (is (= [[:a :d] [:a :b :d]] (shown-after (hide :b) (show :b))))
    (is (= [[:d :a :b] [:d :a] [:d :a :b]]
           (shown-after (move :d :a) (hide :b) (show :b)))))
  (testing "one that the config hides comes in its place"
    (is (= [[:a :b :c :d]] (shown-after (show :c)))))
  (testing "one must be left"
    (is (= [[:a :d] [:d]] (shown-after (hide :b) (hide :a) (hide :d)))))
  (testing "what is done already changes nothing"
    (is (= [] (shown-after (hide :c) (show :a)))))
  (testing "none of it needs a query, and a link has what shows"
    (is (= [[[:b :d] #{} [["columns" "b.d"]]]
            [[:d :b] #{} [["columns" "d.b"]]]]
           (rest (:parts (run [(hide :a) (move :d :b)]))))))
  (testing "another grid's column is another"
    (is (= [] (shown-after (assoc (hide :a) :grid/id :other))))))

(deftest a-restored-view
  (is (= [[[:d :a] #{} [["columns" "d.a"]]]] (rest (:parts (run [(restore "d.a")])))))
  (testing "leaves out what is not there, or comes twice"
    (is (= [[:c :a]] (shown-after (restore "c.x.c.a.")))))
  (testing "is the config's if nothing is left"
    (doseq [event [(restore) (restore "") (restore "x.y") (restore "a; drop table x")]]
      (is (= [:a :b :d] (last (shown-after (hide :a) event))))))
  (testing "shows the others after the one that they follow in the config"
    (is (= [:d :a :b] (last (shown-after (restore "d.a") (show :b)))))
    (is (= [:a :b] (last (shown-after (restore "b") (show :a)))))))

(defn- page-after
  "What the ops of the last draw set, by class and property."
  [events]
  (into {}
        (map (fn [{:keys [selector member args value]}]
               (let [class (second (str/split selector #" \.data-grid__"))]
                 (case member
                   "setAttribute" [[class (first args)] (second args)]
                   [[class member] value]))))
        (peek (:draws (run events)))))

(deftest what-the-browser-shows
  (let [in-column (fn [class column] (str class "[data-column=\"" column "\"]"))
        page (page-after [connect (hide :b)])]
    (is (= (view/columns-style :g config [:a :d])
           (page ["columns-style" "textContent"])))
    (is (= "2 of 4" (page ["columns-count" "textContent"])))
    (is (= [true false false true]
           (map #(page [(in-column "column-option" %) "checked"]) ["a" "b" "c" "d"])))
    (testing "a click means the same whatever happens meanwhile"
      (is (= ["{:type :data-grid/column-hidden, :grid/id :g, :column :a}"
              "{:type :data-grid/column-shown, :grid/id :g, :column :b}"]
             (map #(page [(in-column "column-option" %) "pavlov-send"]) ["a" "b"]))))
    (testing "the first and the last go no further"
      (is (= [["true" "false"] ["false" "true"]]
             (for [column ["a" "d"]]
               (map #(page [(in-column % column) "aria-disabled"])
                    ["move-left" "move-right"])))))
    (is (= "" ((page-after [connect (show :c)]) ["columns-count" "textContent"])))
    (testing "the last one cannot be hidden, and its checkbox stays checked"
      (let [draws (:draws (run [connect (hide :b) (hide :a) (hide :d)]))
            page (page-after [connect (hide :b) (hide :a) (hide :d)])]
        (is (= 4 (count draws)))
        (is (= [true true "true"]
               (map page [[(in-column "column-option" "d") "checked"]
                          [(in-column "column-option" "d") "disabled"]
                          [(in-column "hide-column" "d") "aria-disabled"]])))))
    (testing "the focus moves only if the heading that has it goes"
      (is (contains? (page-after [connect (assoc (hide :b) :heading? true)])
                     ["choose-columns" "focus"]))
      (is (not (contains? page ["choose-columns" "focus"]))))))

(deftest the-style-places-the-cells
  (let [rules (fn [visible & lead-widths]
                (into {}
                      (map (fn [[_ selector declarations]] [selector declarations]))
                      (re-seq #"\[data-grid-id=\"g\"\] (.*) \{ (.*) \}"
                              (view/columns-style
                               :g {:columns [{:id :a} {:id :b :aggregates [:sum]} {:id :c}
                                             {:id :d :aggregates [:max]}]
                                   :lead-widths lead-widths}
                               visible))))
        cell #(str ".data-grid__row:not(.data-grid__group-row) > :nth-child(" % ")")
        label ".data-grid__group-label"
        aggregate #(str ".data-grid__group-row > [data-column=\"" % "\"]")]
    (testing "in a row"
      (let [rules (rules [:c :a :d])]
        (is (= "grid-column: 1; --dg-indent: calc(var(--dg-level, 0) * 1.25rem)"
               (rules (cell 3))))
        (is (= ["grid-column: 2" "display: none" "grid-column: 3"]
               (map (comp rules cell) [1 2 4])))
        (testing "and in one for a group, whose label ends at the first aggregate"
          (is (= "grid-column: 1 / span 2" (rules label)))
          (is (= ["display: none" "grid-column: 3"] (map (comp rules aggregate) ["b" "d"]))))))
    (testing "the aggregates of the first column are beside the label"
      (let [rules (rules [:b :c :a :d])]
        (is (= "grid-column: 1 / span 3" (rules label)))
        (is (= "display: none" (rules (aggregate "b"))))
        (is (= "display: contents" (rules (str label " > [data-column=\"b\"]"))))
        (is (nil? (rules (str label " > [data-column=\"d\"]"))))))
    (testing "all of them are after the cells that a feature puts first"
      (let [rules (rules [:c :a :d] "2rem")]
        (is (= "grid-column: 1" (rules ".data-grid__row > .data-grid__lead:nth-child(1)")))
        (is (= ["grid-column: 3" "display: none" "grid-column: 4"]
               (map (comp rules cell) [2 3 5])))
        (is (= "grid-column: 2 / span 2" (rules label)))
        (is (re-find #"--dg-columns: 2rem var" (rules ".data-grid__table")))))))
