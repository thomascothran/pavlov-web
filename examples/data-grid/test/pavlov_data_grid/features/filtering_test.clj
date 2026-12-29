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
             {:id :notes :type :text}]})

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

(defn- in-dom [dom column class member]
  (get dom [(str "[data-grid-id=\"g\"] .data-grid__filter[data-column=\""
                 (name column) "\"]" (when class (str " ." class)))
            member]))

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
        from [(str "[data-grid-id=\"g\"] .data-grid__filter[data-column=\"name\"]"
                   " .data-grid__filter-from") "value"]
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
