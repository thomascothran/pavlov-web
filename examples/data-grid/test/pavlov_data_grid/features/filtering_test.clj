(ns pavlov-data-grid.features.filtering-test
  "Filtering in a program with no other feature, and no core."
  (:require [clojure.test :refer [are deftest is testing]]
            [pavlov-data-grid.features.filtering :as filtering]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private config
  {:columns [{:id :name :type :text :filter #{:contains :=}}
             {:id :amount :type :integer :filter #{:between :> :=}}
             {:id :price :type :decimal :filter #{:<}}
             {:id :day :type :date :filter #{:<}}
             {:id :at :type :timestamp :filter #{:>}}
             {:id :ok :type :boolean :filter #{:=}}
             {:id :region :type :text :filter #{:in} :options ["east" "west" "north"]}
             {:id :size :type :integer :filter #{:=} :options [1 2]}
             {:id :notes :type :text}
             {:id :load :type :integer :filter #{:< :> :between :not= :empty}
              :max-conditions 3}
             {:id :zone :type :text :filter #{:in :not-in :empty} :options ["a" "b" "c"]
              :max-conditions 2}
             {:id :flag :type :boolean :filter #{:= :not-empty}}
             {:id :blank :type :text :filter #{:empty :not-empty}}]})

(defn- run
  "Return the parts that filtering announces after `events`, and what its ops set."
  [events]
  (let [!parts (atom [])
        !dom (atom {})
        program
        (bp/make-program!
         ((:bthreads filtering/feature) :g config)
         {:subscribers
          {:parts (fn [event _program]
                    (when (= [:g :filters] ((juxt :grid/id :part) event))
                      (swap! !parts conj ((juxt :value :affects :params) event)))
                    (doseq [{:keys [selector member args value]}
                            (get-in event [:event :ops])]
                      (if (= "setAttribute" member)
                        (swap! !dom assoc [selector (first args)] (second args))
                        (swap! !dom assoc [selector member] value))))}})]
    (doseq [event events]
      (bp/submit-event! program (merge {:grid/id :g} event)))
    @(bp/stop! program)
    {:parts @!parts :dom @!dom}))

(defn- filters-after [& events]
  (map first (rest (:parts (run events)))))

(defn- change [column field value]
  {:type :data-grid/filter-changed :column column :field field :value value})

(defn- restore [& params]
  {:type :data-grid/view-restored :params (vec params)})

(def ^:private connect {:type :pavlov.web.server/connected})

(defn- selector [column place class]
  (str "[data-grid-id=\"g\"] .data-grid__filter[data-column=\"" (name column) "\"]"
       (when place (str " .data-grid__filter-condition[data-condition=\"" place "\"]"))
       (when class (str " ." class))))

(defn- in-dom
  "What was set in the first condition of a column, or in the one that `column` names
  as `[column place]`. A place of nil is for the column as a whole."
  [dom column class member]
  (let [[column place] (if (vector? column) column [column 1])]
    (get dom [(selector column place class) member])))

(defn- change-in [column place field value]
  (assoc (change column field value) :condition place))

(defn- add [column]
  {:type :data-grid/filter-added :column column})

(defn- close [column place]
  {:type :data-grid/filter-removed :column column :condition place})

(deftest texts-become-values-of-the-columns-type
  (are [filter column text] (= [{column filter}] (filters-after (change column :from text)))
    [:contains " a%"] :name " a%"
    [:= 12] :amount " +12 "
    [:< 0.5M] :price ".5"
    [:< -12.50M] :price "-12.50"
    [:< (java.time.LocalDate/of 2026 2 28)] :day "2026-02-28"
    [:> (java.time.LocalDateTime/of 2026 2 28 13 45)] :at "2026-02-28T13:45"
    [:= false] :ok "false"
    [:= 2] :size "2"))

(deftest a-mistake-leaves-the-rows-as-they-are
  (are [message column text]
       (let [{:keys [parts dom]} (run [connect (change column :from text)])]
         (and (= 1 (count parts))
              (= message (in-dom dom column "data-grid__filter-error" "textContent"))
              (= "true" (in-dom dom column "data-grid__filter-from" "aria-invalid"))))
    "Enter a whole number" :amount "1.5"
    "Enter a whole number" :amount "99999999999999999999"
    "Enter a number" :price "1e999999999"
    "Enter a number" :price "."
    "Enter a date" :day "2026-02-30"
    "Enter a date and time" :at "2026-02-28"
    "Choose yes or no" :ok "maybe"
    "Choose from the list" :size "3")
  (testing "also when the column had a filter"
    (is (= [{:amount [:= 1]} {:amount [:= 12]}]
           (filters-after (change :amount :from "1")
                          (change :amount :from "1x")
                          (change :amount :from "12")))))
  (testing "and the others can still change"
    (is (= [{:amount [:= 1]} {:amount [:= 1] :name [:contains "a"]}]
           (filters-after (change :amount :from "1")
                          (change :amount :from "1x")
                          (change :name :from "a")))))
  (testing "until it is corrected"
    (let [{:keys [dom]} (run [connect (change :amount :from "1x") (change :amount :from "1")])]
      (is (= "" (in-dom dom :amount "data-grid__filter-error" "textContent")))
      (is (= "false" (in-dom dom :amount "data-grid__filter-from" "aria-invalid")))
      (is (= "true" (in-dom dom :amount nil "data-active"))))))

(deftest operators
  (testing "only those of the column can be chosen"
    (is (= [{:amount [:= 5]} {:amount [:> 5]}]
           (filters-after (change :amount :from "5")
                          (change :amount :operator "gt")
                          (change :amount :operator "lt")
                          (change :amount :operator "or 1=1")))))
  (testing "a range may have one end, and not the wrong way round"
    (is (= [{:amount [:between 5 nil]} {:amount [:between 5 9]} {:amount [:between nil 9]}]
           (filters-after (change :amount :operator "between")
                          (change :amount :from "5")
                          (change :amount :to "9")
                          (change :amount :from "10")
                          (change :amount :from "")))))
  (testing "a second text counts only for a range"
    (is (= [{:amount [:between nil 9]} {}]
           (filters-after (change :amount :operator "between")
                          (change :amount :to "9")
                          (change :amount :operator "eq"))))))

(deftest a-list
  (is (= [{:region [:in "west"]} {:region [:in "east" "west"]} {:region [:in "east"]} {}]
         (filters-after (change :region :option "west")
                        (change :region :option "east")
                        (change :region :option "west")
                        (change :region :option "south")
                        (change :region :option "east"))))
  (testing "ignores fields that it does not have"
    (is (empty? (filters-after (change :region :from "east")
                               (change :region :to "east")
                               (change :name :option "east"))))))

(deftest what-is-typed-is-not-replaced
  (let [typed (run [connect (change :name :from "ea")])
        from [(selector :name 1 "data-grid__filter-from") "value"]
        hidden ["[data-grid-id=\"g\"] .data-grid__clear-filters" "hidden"]]
    (is (= "" (get-in typed [:dom from])))
    (is (false? (get-in typed [:dom hidden])))
    (testing "until the filters are cleared"
      (let [{:keys [parts dom]} (run [connect
                                      (change :name :from "ea")
                                      (change :region :option "east")
                                      (change :amount :operator "gt")
                                      {:type :data-grid/filters-cleared}])]
        (is (= [{} #{:rows} []] (last parts)))
        (is (= "" (get dom from)))
        (is (true? (get dom hidden)))
        (is (= "eq" (in-dom dom :amount "data-grid__filter-operator" "value")))
        (is (false? (in-dom dom :region "data-grid__filter-option[value=\"east\"]"
                            "checked")))))))

(def ^:private many
  [["filter.name.contains" "a&b"]
   ["filter.amount.between" ""] ["filter.amount.between" "9"]
   ["filter.region.in" "east"] ["filter.region.in" "north"]])

(deftest links
  (testing "have the filters, and restoring them is not a change of rows"
    (let [{:keys [parts dom]} (run [connect (apply restore many)])]
      (is (= [{:name [:contains "a&b"]
               :amount [:between nil 9]
               :region [:in "east" "north"]}
              #{}
              many]
             (last parts)))
      (is (= "a&b" (in-dom dom :name "data-grid__filter-from" "value")))
      (is (= "9" (in-dom dom :amount "data-grid__filter-to" "value")))
      (is (false? (in-dom dom :amount "data-grid__filter-to" "hidden")))
      (is (= "2 chosen" (in-dom dom :region "data-grid__filter-chosen" "textContent")))
      (is (true? (in-dom dom :region "data-grid__filter-option[value=\"north\"]" "checked")))))
  (testing "lose what is not allowed, and keep the rest"
    (is (= [{:amount [:= 5]}]
           (filters-after (restore ["filter.name.gt" "a"]
                                   ["filter.notes.eq" "a"]
                                   ["filter.no-such.eq" "a"]
                                   ["filter.region.in" "south"]
                                   ["filter.price.lt" "x"]
                                   ["filter.name.contains" (apply str (repeat 201 "a"))]
                                   ["filter" "a"]
                                   ["filter.amount.eq" "5"])))))
  (testing "without a filter remove those there are"
    (is (= {} (last (filters-after (change :name :from "a") (restore)))))))

(deftest operators-without-a-text
  (testing "apply at once, and hide the text"
    (let [{:keys [parts dom]} (run [connect (change :load :from "5")
                                    (change :load :operator "empty")])]
      (is (= [{:load [:empty]} #{:rows} [["filter.load.empty" ""]]] (last parts)))
      (is (true? (in-dom dom :load "data-grid__filter-inputs" "hidden")))
      (is (= "true" (in-dom dom :load nil "data-active")))
      (is (false? (get dom ["[data-grid-id=\"g\"] .data-grid__clear-filters" "hidden"])))))
  (testing "leave the text for the next operator"
    (is (= [{:load [:< 5]} {:load [:empty]} {:load [:not= 5]}]
           (rest (filters-after (change :load :from "5")
                                (change :load :operator "lt")
                                (change :load :operator "empty")
                                (change :load :operator "neq"))))))
  (testing "hide a mistake"
    (let [{:keys [dom]} (run [connect (change :load :from "x")
                              (change :load :operator "empty")])]
      (is (= "" (in-dom dom :load "data-grid__filter-error" "textContent")))))
  (testing "beside a list"
    (is (= [{:zone [:in "b"]} {:zone [:not-in "b"]} {:zone [:empty]} {:flag [:not-empty]
                                                                       :zone [:empty]}]
           (filters-after (change :zone :option "b")
                          (change :zone :operator "not-in")
                          (change :zone :operator "empty")
                          (change :flag :operator "not-empty")))))
  (testing "do not apply before they are chosen, if a column has nothing else"
    (is (= [{:blank [:empty]} {:blank [:not-empty]} {}]
           (filters-after (change :blank :operator "empty")
                          (change :blank :operator "not-empty")
                          (change :blank :operator ""))))
    (is (empty? (filters-after (change :load :operator "")))))
  (testing "are in links"
    (is (= [{:blank [:not-empty] :zone [:empty]}]
           (filters-after (restore ["filter.blank.not-empty" ""]
                                   ["filter.zone.empty" "anything"]))))))

(deftest several-conditions
  (testing "are joined by \"all\" or \"any\", and one without a text is left out"
    (is (= [{:load [:not= 1]}
            {:load [:all [:not= 1] [:not= 9]]}
            {:load [:any [:not= 1] [:not= 9]]}
            {:load [:not= 9]}
            {}]
           (filters-after (add :load)
                          (change :load :from "1")
                          (change-in :load 2 :from "9")
                          (change :load :match "any")
                          (change :load :match "or 1=1")
                          (change :load :from "")
                          (close :load 2)))))
  (testing "keep their last right value"
    (let [{:keys [parts dom]} (run [connect (add :load)
                                    (change :load :from "1")
                                    (change-in :load 2 :from "2")
                                    (change-in :load 2 :from "2x")
                                    (change :load :from "3")])]
      (is (= {:load [:all [:not= 3] [:not= 2]]} (first (last parts))))
      (is (= "Enter a whole number"
             (in-dom dom [:load 2] "data-grid__filter-error" "textContent")))
      (is (= "" (in-dom dom [:load 1] "data-grid__filter-error" "textContent")))))
  (testing "keep their number when another one closes"
    (is (= [{:load [:all [:not= 2] [:not= 3]]} {:load [:not= 3]} {:load [:not= 4]}]
           (drop 1 (filters-after (add :load) (add :load)
                                  (change-in :load 2 :from "2")
                                  (change-in :load 3 :from "3")
                                  (close :load 2)
                                  (change-in :load 3 :from "4"))))))
  (testing "are no more than the config allows, and only the open ones change"
    (is (empty? (filters-after (add :name) (change-in :name 2 :from "a")
                               (change-in :load 2 :from "1")
                               (add :load) (add :load) (add :load)
                               (change-in :load 4 :from "1")
                               (close :load 1) (close :load 9)
                               (close :load 3)
                               (change-in :load 3 :from "1")))))
  (testing "go when the filters are cleared"
    (let [{:keys [parts dom]} (run [connect (add :load)
                                    (change-in :load 2 :from "2")
                                    (change :load :match "any")
                                    {:type :data-grid/filters-cleared}])]
      (is (= {} (first (last parts))))
      (is (true? (in-dom dom [:load 2] nil "hidden")))
      (is (true? (in-dom dom [:load nil] "data-grid__filter-match" "hidden")))
      (is (true? (in-dom dom [:load nil] "data-grid__filter-match-choice[value=\"all\"]"
                         "checked"))))))

(deftest opening-and-closing-a-condition
  (let [focused? (fn [dom column class]
                   (contains? dom [(apply selector (conj column class)) "focus"]))
        two [connect (add :load)
             (change-in :load 2 :from "2")
             (change-in :load 2 :operator "gt")]]
    (testing "shows it, with the switch, and goes to it"
      (let [{:keys [dom]} (run (take 2 two))]
        (is (false? (in-dom dom [:load 2] nil "hidden")))
        (is (true? (in-dom dom [:load 3] nil "hidden")))
        (is (false? (in-dom dom [:load nil] "data-grid__filter-match" "hidden")))
        (is (= "false" (in-dom dom [:load nil] "data-grid__add-filter" "aria-disabled")))
        (is (focused? dom [:load 2] "data-grid__filter-operator"))))
    (testing "ends when there are no more"
      (let [{:keys [dom]} (run (conj two (add :load)))]
        (is (= "true" (in-dom dom [:load nil] "data-grid__add-filter" "aria-disabled")))))
    (testing "hides it, and goes to the button that opens one"
      (let [{:keys [dom]} (run (conj two (close :load 2)))]
        (is (true? (in-dom dom [:load 2] nil "hidden")))
        (is (true? (in-dom dom [:load nil] "data-grid__filter-match" "hidden")))
        (is (focused? dom [:load nil] "data-grid__add-filter"))))
    (testing "starts it empty, whatever was in it before"
      (let [{:keys [dom]} (run (conj two (close :load 2) (add :load)))]
        (is (= "" (in-dom dom [:load 2] "data-grid__filter-from" "value")))
        (is (= "neq" (in-dom dom [:load 2] "data-grid__filter-operator" "value")))
        (is (= "false" (in-dom dom [:load 2] nil "data-active")))))
    (testing "does not touch what is typed in the others"
      (let [{:keys [dom]} (run (conj two (change :load :from "1") (add :load)))]
        (is (= "" (in-dom dom [:load 1] "data-grid__filter-from" "value")))
        (is (= "" (in-dom dom [:load 2] "data-grid__filter-from" "value")))))))

(deftest links-with-several-conditions
  (let [view [["filter.load.lt" "10"]
              ["filter.load.2.between" "50"] ["filter.load.2.between" "60"]
              ["filter.load.3.empty" ""]
              ["filter.load.match" "any"]
              ["filter.zone.in" "a"]
              ["filter.zone.2.not-in" "b"] ["filter.zone.2.not-in" "c"]]
        {:keys [parts dom]} (run [connect (apply restore view)])]
    (is (= [{:load [:any [:< 10] [:between 50 60] [:empty]]
             :zone [:all [:in "a"] [:not-in "b" "c"]]}
            #{}
            view]
           (last parts)))
    (is (= "60" (in-dom dom [:load 2] "data-grid__filter-to" "value")))
    (is (= "empty" (in-dom dom [:load 3] "data-grid__filter-operator" "value")))
    (is (true? (in-dom dom [:load nil] "data-grid__filter-match-choice[value=\"any\"]"
                       "checked")))
    (is (= "2 chosen" (in-dom dom [:zone 2] "data-grid__filter-chosen" "textContent"))))
  (testing "lose what is not allowed, and keep the rest"
    (let [{:keys [parts dom]} (run [connect (restore ["filter.load.3.lt" "7"]
                                                     ["filter.load.2.lt" "x"]
                                                     ["filter.load.4.lt" "1"]
                                                     ["filter.load.0.lt" "1"]
                                                     ["filter.load.match" "none"]
                                                     ["filter.name.2.eq" "a"])])]
      (is (= [{:load [:< 7]} #{} [["filter.load.3.lt" "7"]]] (last parts)))
      (is (true? (in-dom dom [:load 2] nil "hidden")))
      (is (false? (in-dom dom [:load 3] nil "hidden"))))))
