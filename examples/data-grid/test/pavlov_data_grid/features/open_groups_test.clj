(ns pavlov-data-grid.features.open-groups-test
  "Open groups in a program with no other feature, and no core. The test is the page around
  them, and the database."
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.open-groups :as open-groups]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private config
  {:group-page-size 10
   :max-group-depth 2
   :max-open-groups 3
   :columns [{:id :region :group? true} {:id :status :group? true}]
   :rows->html (constantly "")})

(defn- run
  "What the bthreads ask for after `events`: `[path page]` for a query for a group,
  `[:closed address]` for one that they close, and `[:focus path]`."
  [events]
  (let [!asked (atom [])
        program (bp/make-program!
                 ((:bthreads open-groups/feature) :g config)
                 {:subscribers
                  {:asked
                   (fn [{:keys [type purpose parts group by-user? path]} _program]
                     (case type
                       :data-grid/query-requested
                       (when (= :group purpose)
                         (swap! !asked conj [(mapv peek (get-in parts [:group :path]))
                                             (get-in parts [:group :number])]))
                       :data-grid/group-closed
                       (when-not by-user? (swap! !asked conj [:closed group]))
                       :data-grid/focus-requested (swap! !asked conj [:focus path])
                       nil))}})]
    (doseq [event events]
      (bp/submit-event! program (assoc event :grid/id :g)))
    @(bp/stop! program)
    @!asked))

(defn- open
  ([address] {:type :data-grid/group-opened :group address})
  ([address page] (assoc (open address) :page page)))
(defn- close [address]
  {:type :data-grid/group-closed :group address :by-user? true})

(defn- query [id & columns]
  {:type :data-grid/query-requested :purpose :rows :request/id id
   :parts {:grouping {:columns (vec columns) :focus []}}})

(defn- groups [values]
  (for [value values] {:value value :count 25}))

(defn- page [id & regions]
  {:type :data-grid/page-shown :address [id] :group-by :region :rows (groups regions)})

(defn- answer
  "The groups in an open group."
  [address attempt & statuses]
  {:type :data-grid/rows-loaded :purpose :group :group address :request/id attempt
   :group-by :status :rows (groups statuses) :more? false})

(def ^:private two-levels [(query 1 :region :status) (page 1 "east" "west" "north")])
(def ^:private one-level [(query 1 :region) (page 1 "east" "west" "north" "south")])

(deftest pages-of-a-group
  (is (= [[["west"] 1] [["west"] 3] [["west"] 2]]
         (run (into one-level [(open [1 1]) (open [1 1] 3) (open [1 1] 2)]))))
  (testing "end where its rows do"
    (is (= [[["west"] 3]] (run (into one-level [(open [1 1] 99)])))))
  (testing "but how many groups are in a group is unknown"
    (is (= [[["west"] 99]] (run (into two-levels [(open [1 1] 99)])))))
  (testing "of groups have their own addresses"
    (is (= [[["east"] 1] [["east"] 2] [["east" "new"] 1]]
           (run (into two-levels
                      [(open [1 0]) (answer [1 0] 1 "up" "down")
                       (open [1 0] 2) (answer [1 0] 2 "low" "new")
                       ;; a click on what was there before
                       (open [1 0 0])
                       (open [1 0 11])]))))))

(deftest groups-stay-open-when-the-rows-change
  (testing "wherever they are on the new page, but not if they are gone"
    (is (= [[["east"] 1] [["north"] 1] [["north"] 1]]
           (run (into one-level [(open [1 0]) (open [1 2])
                                 (query 2 :region) (page 2 "north" "west")])))))
  (testing "not those that were closed"
    (is (= [[["east"] 1]]
           (run (into one-level [(open [1 0]) (close [1 0])
                                 (query 2 :region) (page 2 "east")])))))
  (testing "from their first page"
    (is (= [[["east"] 1] [["east"] 2] [["east"] 1]]
           (run (into one-level [(open [1 0]) (open [1 0] 2)
                                 (query 2 :region) (page 2 "east")])))))
  (testing "with those in them"
    (is (= [[["east"] 1] [["east" "down"] 1] [["east"] 1] [["east" "down"] 1]]
           (run (into two-levels
                      [(open [1 0]) (answer [1 0] 1 "up" "down") (open [1 0 1])
                       (query 2 :region :status) (page 2 "west" "east")
                       (answer [2 1] 0 "down" "up")])))))
  (testing "also when the rows change again before they have loaded"
    (is (= [[["east"] 1] [["east" "down"] 1] [["east"] 1] [["east"] 1] [["east" "down"] 1]]
           (run (into two-levels
                      [(open [1 0]) (answer [1 0] 1 "up" "down") (open [1 0 1])
                       (query 2 :region :status)
                       (query 3 :region :status) (page 3 "east")
                       (query 4 :region :status) (page 4 "east")
                       (answer [4 0] 0 "up" "down")])))))
  (testing "but not one that is no longer among the first in its group"
    (is (= [[["east"] 1] [["east" "down"] 1] [["east"] 1] [["east"] 1]]
           (run (into two-levels
                      [(open [1 0]) (answer [1 0] 1 "up" "down") (open [1 0 1])
                       (query 2 :region :status) (page 2 "east") (answer [2 0] 0 "up")
                       (query 3 :region :status) (page 3 "east")
                       (answer [3 0] 0 "up" "down")])))))
  (testing "nor what is in one that the user closes and opens"
    (is (= [[["east"] 1] [["east" "down"] 1] [["east"] 1] [["east"] 1]]
           (run (into two-levels
                      [(open [1 0]) (answer [1 0] 1 "up" "down") (open [1 0 1])
                       (query 2 :region :status) (page 2 "east")
                       (close [2 0]) (open [2 0]) (answer [2 0] 1 "up" "down")
                       (answer [2 0] 0 "up" "down")]))))))

(deftest only-so-many-are-open
  (testing "the oldest closes"
    (is (= [[["east"] 1] [["west"] 1] [["north"] 1] [["south"] 1] [:closed [1 0]]]
           (run (into one-level (map #(open [1 %]) (range 4)))))))
  (testing "another page of a group makes it the last one opened"
    (is (= [:closed [1 1]]
           (last (run (into one-level [(open [1 0]) (open [1 1]) (open [1 2])
                                       (open [1 0] 2) (open [1 3])]))))))
  (testing "one that was closed does not count"
    (is (not-any? #(= :closed (first %))
                  (run (into one-level [(open [1 0]) (open [1 1]) (close [1 1])
                                        (open [1 2]) (open [1 3])])))))
  (testing "nor does a click on what is not there"
    (is (not-any? #(= :closed (first %))
                  (run (into one-level [(open [1 0]) (open [1 1]) (open [1 2])
                                        (open [1 9]) (open [7 0])])))))
  (testing "a group closes before the one that it is in, and never the one just opened"
    (is (= [[:closed [1 0 0]] [:closed [1 1]]]
           (filter #(= :closed (first %))
                   (run (into two-levels
                              [(open [1 0]) (answer [1 0] 1 "up" "down") (open [1 0 0])
                               (open [1 1]) (open [1 2])
                               (open [1 0 1])]))))))
  (testing "and is not open on the next page"
    (is (= #{["west"] ["north"] ["south"]}
           (set (map first
                     (drop 5 (run (-> (into one-level (map #(open [1 %]) (range 4)))
                                      (conj (query 2 :region)
                                            (page 2 "south" "east" "north" "west")))))))))))

(deftest a-group-to-focus-on
  (is (= [[:focus [[:region "west"]]]]
         (run (into one-level [{:type :data-grid/group-focused :group [1 1]}]))))
  (testing "inside another"
    (is (= [:focus [[:region "east"] [:status "down"]]]
           (last (run (into two-levels
                            [(open [1 0]) (answer [1 0] 1 "up" "down")
                             {:type :data-grid/group-focused :group [1 0 1]}]))))))
  (testing "but not on a page that has gone"
    (is (= [] (run (into one-level [(query 2 :region)
                                    {:type :data-grid/group-focused :group [1 1]}]))))))
