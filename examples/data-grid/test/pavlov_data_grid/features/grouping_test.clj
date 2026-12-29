(ns pavlov-data-grid.features.grouping-test
  "Grouping in a program with no other feature, and no core."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.grouping :as grouping]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private config
  {:max-group-depth 2
   :group-label (fn [_column-id value] (str value))
   :columns [{:id :region :label "Region" :group? true}
             {:id :status :label "Status" :group? true}
             {:id :day :label "Day" :group? true}
             {:id :node :label "Node"}]})

(defn- run
  "What is announced after `events`, as `:parts` and `:focuses`, and what the DOM ops set."
  [events]
  (let [!parts (atom [])
        !focuses (atom [])
        !ops (atom {})
        program (bp/make-program!
                 ((:bthreads grouping/feature) :g config)
                 {:subscribers
                  {:seen (fn [event _program]
                           (when (= :data-grid/part-changed (:type event))
                             (swap! !parts conj
                                    ((juxt (comp :columns :value) :affects :params) event))
                             (swap! !focuses conj (:focus (:value event))))
                           (doseq [{:keys [selector member value args]}
                                   (get-in event [:event :ops])]
                             (swap! !ops assoc
                                    [(subs selector (count "[data-grid-id=\"g\"] .data-grid__"))
                                     (if (= "setAttribute" member) (first args) member)]
                                    (if (= "setAttribute" member) (second args) value))))}})]
    (doseq [event events]
      (bp/submit-event! program (assoc event :grid/id :g)))
    @(bp/stop! program)
    {:parts @!parts :focuses @!focuses :ops @!ops}))

(defn- add [column] {:type :data-grid/grouping-added :column column})
(defn- drop-column [column] {:type :data-grid/grouping-removed :column column})
(defn- view [& columns]
  {:type :data-grid/view-restored :params (mapv #(vector "group" %) columns)})

(deftest columns-are-added-and-removed
  (is (= [[[] #{} []]
          [[:status] #{:rows} [["group" "status"]]]
          [[:status :region] #{:rows} [["group" "status"] ["group" "region"]]]
          [[:region] #{:rows} [["group" "region"]]]]
         (:parts (run [(add :status) (add :region) (drop-column :status)]))))
  (testing "not twice, nor deeper than the config allows"
    (is (= [[] [:status] [:status :region]]
           (map first (:parts (run [(add :status) (add :status) (add :region) (add :day)
                                    (drop-column :day)])))))))

(defn- put [column & [before]]
  {:type :data-grid/grouping-placed :column column :before before})

(deftest columns-are-dropped-in-a-place
  (let [after (fn [& events] (first (peek (:parts (run events)))))]
    (testing "new ones"
      (is (= [:status] (after (put :status))))
      (is (= [:status :region] (after (put :status) (put :region))))
      (is (= [:region :status] (after (put :status) (put :region :status)))))
    (testing "and those that were there"
      (is (= [:region :status]
             (after (add :status) (add :region) (put :region :status))
             (after (add :status) (add :region) (put :status))))
      (is (= [:status :region]
             (after (add :status) (add :region) (put :region :region)))))
    (testing "but no more than there is room for"
      (is (= [:status :region] (after (add :status) (add :region) (put :day :status)))))
    (testing "at the end, if the other column has gone"
      (is (= [:status :region] (after (add :status) (put :region :day)))))
    (testing "with nothing new to ask the database if nothing changed"
      (is (= 2 (count (:parts (run [(add :status) (put :status)]))))))))

(deftest a-view-is-restored-without-what-is-not-allowed
  (is (= [[[] #{} []]
          [[:day :region] #{} [["group" "day"] ["group" "region"]]]]
         (:parts (run [(view "node" "day" "day" "nonsense" "region" "status")]))))
  (testing "and a view without groups has none"
    (is (= [[] [:day] []]
           (map first (:parts (run [(add :day) (view)])))))))

(deftest the-bar-shows-the-grouping
  (let [connected {:type :pavlov.web.server/connected}
        chip #(str "group-chip[data-place=\"" % "\"]")
        choice #(str "group-choice[data-column=\"" % "\"]")]
    (testing "a chip for each column, which removes it"
      (let [ops (:ops (run [connected (add :status) (add :region) (drop-column :status)]))]
        (is (= "Region" (ops [(chip 0) "textContent"])))
        (is (= "{:type :data-grid/grouping-removed, :grid/id :g, :column :region}"
               (ops [(chip 0) "pavlov-send"])))
        (is (= [false true] (map #(ops [(chip %) "hidden"]) [0 1])))
        (is (= {"region" true "status" false "day" false}
               (into {} (for [id ["region" "status" "day"]]
                          [id (ops [(choice id) "hidden"])]))))
        (testing "after which the focus is on the button to add one"
          (is (contains? ops ["add-group" "focus"])))))
    (testing "without room for more, there is no button to add one"
      (let [ops (:ops (run [connected (add :status) (add :region)]))]
        (is (true? (ops ["add-group" "hidden"])))
        (is (contains? ops [(chip 1) "focus"]))))
    (testing "a link does not take the focus"
      (is (not-any? #(= "focus" (second %))
                    (keys (:ops (run [connected (view "day")]))))))))

(defn- focus [& path] {:type :data-grid/focus-requested :path (vec path)})
(defn- leave [depth] {:type :data-grid/focus-left :depth depth})

(deftest a-group-in-focus
  (let [start [(add :status) (add :region)]
        after (fn [& events]
                (let [{:keys [parts focuses]} (run (into start events))]
                  [(first (peek parts)) (peek focuses)]))]
    (testing "takes its column out of the grouping, until the user leaves it"
      (is (= [[:region] [[:status "down"]]] (after (focus [:status "down"]))))
      (is (= [[] [[:status "down"] [:region nil]]]
             (after (focus [:status "down"]) (focus [:region nil]))
             (after (focus [:status "down"] [:region nil]))))
      (is (= [[:region] [[:status "down"]]]
             (after (focus [:status "down"] [:region nil]) (leave 1))))
      (is (= [[:status :region] []]
             (after (focus [:status "down"] [:region nil]) (leave 0)))))
    (testing "must fit the grouping"
      (is (= [[:status :region] []] (after (focus [:region "east"])))))
    (testing "goes when its column does, and stays when another does"
      (is (= [[:region] []] (after (focus [:status "down"]) (drop-column :status))))
      (is (= [[] [[:status "down"]]]
             (after (focus [:status "down"]) (drop-column :region)))))))

(deftest the-bar-accepts-what-can-be-dropped
  (let [accepted (fn [& events]
                   (get-in (run (into [{:type :pavlov.web.server/connected}] events))
                           [:ops ["group-bar" "pavlov-accepts"]]))]
    (is (= "region status day" (accepted) (accepted (add :day))))
    (testing "only a new order when there is no room"
      (is (= "day region" (accepted (add :day) (add :region)))))
    (testing "not a column in focus, which stays first"
      (is (= "region day" (accepted (add :status) (focus [:status "down"]))))
      (is (= [[:status :region] []]
             (let [{:keys [parts focuses]}
                   (run [(add :status) (focus [:status "down"]) (put :status) (put :region)
                         (put :status :region) (leave 0)])]
               [(first (peek parts)) (peek focuses)]))))))

(deftest a-focus-in-a-link
  (let [column-of-type (fn [type] {:id :region :label "Region" :type type :group? true})
        there-and-back
        (fn [type value]
          (with-redefs [config (assoc config :columns [(column-of-type type)])]
            (let [params (peek (peek (:parts (run [(add :region) (focus [:region value])]))))
                  restored (run [{:type :data-grid/view-restored :params params}])]
              (is (= params (peek (peek (:parts restored)))) "the link stays the same")
              (get-in (peek (:focuses restored)) [0 1] ::none))))]
    (doseq [[type values]
            {:text ["east" "" "it's 100%"]
             :other ["calm"]
             :boolean [true false]
             :integer [7 -7 (biginteger 100000000000000000000)]
             :decimal [1.50M -0.25M 0.1 1.0E300 1.0E-7 ##Inf]
             :date [(java.time.LocalDate/of 2026 1 2)]
             :timestamp [(java.time.LocalDateTime/of 2026 1 2 3 4)
                         (java.time.LocalDateTime/of 2026 1 2 3 4 5 678000000)
                         (java.time.OffsetDateTime/parse "2026-01-02T03:04:05+02:00")]}
            value (conj values nil)]
      (is (let [back (there-and-back type value)]
            (if (number? value) (== value back) (= value back)))
          (pr-str type value)))
    (testing "a time from PostgreSQL's driver"
      (is (= (java.time.LocalDateTime/of 2026 1 2 3 4)
             (there-and-back :timestamp (java.sql.Timestamp/valueOf "2026-01-02 03:04:00")))))
    (testing "a number with few bits, as the database compares it with others"
      (is (= (bigdec (str (double (float 0.1)))) (there-and-back :decimal (float 0.1)))))
    (testing "what is wrong is left out"
      (doseq [[type text] [[:integer "x"] [:integer ""] [:decimal "."] [:decimal "1.2.3"]
                           [:boolean "maybe"] [:date "2026-13-01"] [:timestamp "today"]
                           [:text (apply str (repeat 201 "x"))]]]
        (with-redefs [config (assoc config :columns [(column-of-type type)])]
          (let [{:keys [parts focuses]}
                (run [{:type :data-grid/view-restored
                       :params [["group" "region"] ["focus.region" text]]}])]
            (is (= [[:region] []] [(first (peek parts)) (peek focuses)])
                (pr-str type text))))))
    (testing "and so is one on a column that is not grouped by, or after a gap"
      (let [{:keys [parts focuses]}
            (run [{:type :data-grid/view-restored
                   :params [["group" "region"] ["group" "status"]
                            ["focus.status" "down"] ["focus.day" "2026-01-02"]]}])]
        (is (= [[:region :status] []] [(first (peek parts)) (peek focuses)]))))))

(deftest the-way-back-from-a-focus
  (let [connected {:type :pavlov.web.server/connected}
        crumb #(str "crumb[data-place=\"" % "\"]")
        ops-after (fn [& events]
                    (:ops (run (into [connected (add :status) (add :region)] events))))]
    (let [ops (ops-after (focus [:status "down"]))]
      (is (false? (ops ["crumbs" "hidden"])))
      (is (= [false false true] (map #(ops [(crumb %) "hidden"]) (range 3))))
      (is (= ["false" "true"] (map #(ops [(crumb %) "aria-current"]) (range 2))))
      (is (= ["Status" "down"]
             (for [class ["group-column" "group-value"]]
               (ops [(str (crumb 1) " .data-grid__" class) "textContent"]))))
      (is (= "Region" (ops [(str "group-chip[data-place=\"0\"]") "textContent"])))
      (testing "and the keyboard is there"
        (is (contains? ops [(crumb 1) "focus"])))
      (testing "without a choice of the column in focus, nor room for more"
        (is (true? (ops ["group-choice[data-column=\"status\"]" "hidden"])))
        (is (true? (ops ["add-group" "hidden"])))))
    (let [ops (ops-after (focus [:status "down"]) (leave 0))]
      (is (true? (ops ["crumbs" "hidden"])))
      (is (= "Status" (ops [(str "group-chip[data-place=\"0\"]") "textContent"])))
      (is (contains? ops ["group-chip[data-place=\"0\"]" "focus"])))))
