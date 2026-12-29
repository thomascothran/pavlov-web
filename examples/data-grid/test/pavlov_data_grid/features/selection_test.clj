(ns pavlov-data-grid.features.selection-test
  "Selecting in a program with no other feature, and no core."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.features.selection :as selection]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- rows [ids]
  (for [id ids] {[:row-key :id] id}))

(defn- page [address ids]
  {:type :data-grid/page-shown :address address :rows (rows ids)})

(defn- group [address offset ids]
  {:type :data-grid/group-shown :address address :offset offset :rows (rows ids)})

(defn- toggle
  ([row] {:type :data-grid/row-toggled :row row})
  ([row shift?] (assoc (toggle row) :shift? shift?)))

(def ^:private toggle-page {:type :data-grid/page-selection-toggled})
(def ^:private clear {:type :data-grid/selection-cleared})

(defn- run
  "Call `on-event` with each event of a program in which `events` happen."
  [limit events on-event]
  (let [program (bp/make-program!
                 ((:bthreads selection/feature) :g {:selection {:max limit} :row-key [:id]})
                 {:subscribers {:events (fn [event _program] (on-event event))}})]
    (doseq [event (cons {:type :pavlov.web.server/connected} events)]
      (bp/submit-event! program (assoc event :grid/id :g)))
    @(bp/stop! program)))

(defn- selections
  "The IDs of the selected rows after each change, or `:refused`."
  [limit & events]
  (let [!seen (atom [])]
    (run limit events
      (fn [{:keys [type row-keys]}]
        (case type
          :data-grid/selection-changed (swap! !seen conj (mapv :id row-keys))
          :data-grid/selection-refused (swap! !seen conj :refused)
          nil)))
    @!seen))

(deftest rows-are-selected-one-by-one
  (is (= [[12] [12 10] [10] []]
         (selections 9 (page [1] [10 11 12])
                     (toggle [1 2]) (toggle [1 0]) (toggle [1 2]) clear))))

(deftest a-selection-lasts-when-the-rows-change
  (is (= [[10] [10 21] [21]]
         (selections 9 (page [1] [10 11]) (toggle [1 0])
                     (page [2] [20 21]) (toggle [2 1])
                     (page [3] [10]) (toggle [3 0])))))

(deftest a-click-on-a-row-that-is-gone-does-nothing
  (is (= [[20]]
         (selections 9 (page [1] [10 11]) (page [2] [20])
                     (toggle [1 0]) (toggle [2 7]) (toggle [2 0])))))

(deftest shift-selects-as-far-as-the-last-one
  (testing "in either direction"
    (is (= [[11] [11 12 13]] (selections 9 (page [1] [10 11 12 13 14])
                                         (toggle [1 1]) (toggle [1 3] true))))
    (is (= [[13] [13 11 12]] (selections 9 (page [1] [10 11 12 13 14])
                                         (toggle [1 3]) (toggle [1 1] true)))))
  (testing "and takes back as well"
    (is (= [] (last (selections 9 (page [1] [10 11 12]) toggle-page
                                (toggle [1 0]) (toggle [1 2] true))))))
  (testing "but only as far as the rows are the same"
    (is (= [[11] [11 22]] (selections 9 (page [1] [10 11]) (toggle [1 1])
                                      (page [2] [20 21 22]) (toggle [2 2] true))))))

(deftest all-rows-in-view-are-selected-together
  (is (= [[11] [11 10 12] []]
         (selections 9 (page [1] [10 11 12]) (toggle [1 1]) toggle-page toggle-page)))
  (is (= [] (selections 9 toggle-page))))

(deftest rows-in-groups-can-be-selected
  (let [groups {:type :data-grid/page-shown :address [1] :group-by :region
                :rows [{:value "a"} {:value "b"}]}]
    (is (= [[31] [31 40]]
           (selections 9 groups (group [1 0] 50 [30 31]) (group [1 1] 0 [40])
                       (toggle [1 0]) (toggle [1 0 51]) (toggle [1 1 0]))))
    (testing "until the group closes, or shows another page"
      (is (= [[40]]
             (selections 9 groups (group [1 0] 0 [30 31]) (group [1 1] 0 [40])
                         {:type :data-grid/group-closed :group [1 0]}
                         (toggle [1 0 0]) toggle-page)))
      (is (= [[32]]
             (selections 9 groups (group [1 0] 0 [30 31]) (group [1 0] 2 [32])
                         (toggle [1 0 0]) (toggle [1 0 2])))))))

(deftest too-many-are-refused-as-a-whole
  (is (= [[10] :refused [10 11] :refused [11]]
         (selections 2 (page [1] [10 11 12]) (toggle [1 0]) toggle-page
                     (toggle [1 1]) (toggle [1 2]) (toggle [1 0])))))

;; What the browser shows

(defn- address-of [selector]
  (mapv parse-long (str/split (second (re-find #"data-row=\"([0-9.]+)\"" selector)) #"\.")))

(defn- apply-op
  [browser {:keys [selector member value args]}]
  (cond
    (str/includes? selector "data-row")
    (reduce (fn [browser selector]
              (let [address (address-of selector)
                    path [:rows address (if (= "checked" member) :box :row)]]
                (cond-> browser
                  (get-in browser [:rows address])
                  (assoc-in path (if (= "checked" member) value (= "true" (second args)))))))
            browser
            (str/split selector #", "))

    (str/includes? selector "select-page")
    (cond-> browser (not= "focus" member) (assoc-in [:page member] value))

    :else (assoc-in browser [:bar member] value)))

(defn- without [rows address]
  (into {} (remove #(= address (take (count address) (key %)))) rows))

(defn- drawn [address offset ids]
  (into {} (map-indexed (fn [i id] [(conj address (+ offset i)) {:id id :row false :box false}]))
        ids))

(defn- browser-after
  "Stand in for the browser: new rows have no mark, and a checkbox changes by itself when it
  is clicked."
  [browser {:keys [type address group offset rows row row-keys event]}]
  (let [ids (map #(get % [:row-key :id]) rows)]
    (case type
      :data-grid/page-shown (assoc browser :rows (drawn address 0 ids))
      :data-grid/group-shown (update browser :rows
                                     #(merge (without % address) (drawn address offset ids)))
      :data-grid/group-closed (update browser :rows without group)
      :data-grid/row-toggled (cond-> browser
                               (get-in browser [:rows row])
                               (update-in [:rows row :box] not))
      :data-grid/page-selection-toggled (update-in browser [:page "checked"] not)
      :data-grid/selection-changed (assoc browser :selected (set (map :id row-keys)))
      :pavlov.web.server/send-event (reduce apply-op browser (:ops event))
      browser)))

(defn- random-event
  [^java.util.Random random page-number]
  (let [n #(.nextInt random (int %))
        ids (fn [] (take (n 5) (shuffle (range 12))))]
    (case (n 8)
      0 (page [page-number] (ids))
      1 (group [page-number (n 2)] (* 5 (n 2)) (ids))
      2 {:type :data-grid/group-closed :group [page-number (n 2)]}
      (3 4) (toggle [page-number (n 5)] (zero? (n 3)))
      5 (toggle [page-number (n 2) (n 10)] (zero? (n 3)))
      6 toggle-page
      7 (if (zero? (n 3)) clear (toggle [page-number (n 5)])))))

(deftest the-browser-shows-what-is-selected
  (doseq [seed (range 300)]
    (let [random (java.util.Random. seed)
          events (cons (page [1] [1 2 3 4]) (repeatedly 25 #(random-event random 1)))
          !browser (atom {:rows {} :page {"checked" false "indeterminate" false}
                          :bar {"hidden" true} :selected #{}})]
      (run 6 events
        #(swap! !browser browser-after %))
      (let [{:keys [rows page bar selected]} @!browser
            marks (map #(contains? selected (:id %)) (vals rows))]
        (is (every? (fn [{:keys [id row box]}] (= (contains? selected id) row box))
                    (vals rows))
            (str "seed " seed))
        (is (= {"checked" (boolean (and (seq marks) (every? true? marks)))
                "indeterminate" (boolean (and (some true? marks) (some false? marks)))}
               page)
            (str "seed " seed))
        (when (seq selected)
          (is (false? (get bar "hidden")))
          (is (str/starts-with? (get bar "textContent") (str (count selected) " selected"))))))))
