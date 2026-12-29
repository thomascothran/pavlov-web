(ns pavlov-data-grid.cells-test
  "What a cell shows, from the database to the browser."
  (:require [clojure.string :as str]
            [clojure.test :refer [are deftest is testing]]
            [pavlov-data-grid.browser :as browser]
            [pavlov-data-grid.cells :as cells]
            [pavlov-data-grid.databases :as databases]
            [pavlov-data-grid.grid :as grid]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- cell-html
  "The HTML in each cell, for each row."
  [browser grid-id]
  (for [row (rest (str/split (browser/body browser grid-id) #"<div class=\"data-grid__row\" role=\"row\">"))]
    (mapv second (re-seq #"role=\"gridcell\"[^>]*>(.*?)</div>" row))))

(defn- shown
  "The cells of a grid over the first readings."
  [datasource config options]
  (browser/with-page
    {:all (grid/make-grid (merge {:label "Readings"
                                  :source {:table :readings}
                                  :row-key [:id]
                                  :page-size 4}
                                 config)
                          (assoc options :datasource datasource))}
    (fn [browser]
      (browser/wait-until-loaded browser :all)
      (cell-html browser :all))))

(deftest values-have-a-text
  (are [text column value] (= text ((cells/make-value->text column) value))
    "" {:type :integer} nil
    "1234" {:type :integer} 1234
    "Yes" {:type :boolean} true
    "No" {:type :boolean} false
    "2026-01-02 03:04:05" {:type :timestamp} (java.sql.Timestamp/valueOf "2026-01-02 03:04:05")
    "" {:type :integer :format "#,##0"} nil
    "1,234,567" {:type :integer :format "#,##0"} 1234567
    "$1,234.50" {:type :decimal :format "$#,##0.00"} 1234.5M
    ;; Away from zero, and not to the nearest even one.
    "0.13" {:type :decimal :format "0.00"} 0.125M
    "50%" {:type :decimal :format "0%"} 0.5
    "2 Jan 2026" {:type :date :format "d MMM yyyy"} (java.time.LocalDate/of 2026 1 2)
    "2 Jan 2026" {:type :date :format "d MMM yyyy"} (java.sql.Date/valueOf "2026-01-02")
    "03:04" {:type :timestamp :format "HH:mm"} (java.sql.Timestamp/valueOf "2026-01-02 03:04:05")
    "03:04" {:type :timestamp :format "HH:mm"} (java.time.LocalDateTime/of 2026 1 2 3 4)))

(deftest a-format-shows-values-of-each-type
  (databases/with-each
    (fn [datasource]
      ;; Worked out by hand from the first reading.
      (is (= ["01" "2.8" "26 Feb 2026" "01/02 01:50"]
             (first (shown datasource
                           {:columns [{:id :id :label "ID" :format "00"}
                                      {:id :price :label "Price" :format "0.0"}
                                      {:id :day :label "Day" :format "d MMM yyyy"}
                                      {:id :at :column :taken_at :label "At"
                                       :format "dd/MM HH:mm"}]}
                           {})))))))

(deftest a-cell-can-be-drawn
  (databases/with-each
    (fn [datasource]
      (let [!cells (atom [])
            html (shown datasource
                        {:columns [{:id :price :label "Price" :format "0.00"}
                                   {:id :kind :column :name :label "Kind"}]}
                        {:cells {:price {:needs #{:id :region :kind}
                                         :render (fn [cell]
                                                   (swap! !cells conj cell)
                                                   (let [{:keys [text row]} cell]
                                                     [:b {:title (:region row)}
                                                      text " " (:id row)]))}}})]
        (is (= ["<b title=\"east\">2.75 1</b>" "50!"] (first html)))
        (testing "with the row, and with columns that the grid does not show"
          (is (= {:text "2.75" :row {:kind "50!" :id 1 :region "east"}}
                 (-> (first @!cells)
                     (dissoc :value)
                     (update :row dissoc :price))))
          (is (== 2.75 (:value (first @!cells)))))))))

(deftest a-cell-that-fails-shows-its-text
  (databases/with-each
    (fn [datasource]
      (let [log (java.io.StringWriter.)]
        ;; The cell is drawn on this thread or on that of the query, which sees only
        ;; the root binding.
        (with-redefs [*err* log]
          (binding [*err* log]
            (is (= [["1" "50!"] ["2" "it's"]]
                   (take 2 (shown datasource
                                  {:columns [{:id :id :label "ID"}
                                             {:id :name :label "Name"}]}
                                  ;; Hiccup is lazy, so this fails when it is drawn.
                                  {:cells {:id {:render (fn [_]
                                                          (map #(/ % 0) [1]))}}}))))))
        (is (str/includes? (str log) "cell :id failed grid=:all error=Divide by zero"))))))

(deftest markup-in-a-drawn-cell-is-text
  (databases/with-each
    (fn [datasource]
      (is (= [["<a title=\"&quot;&gt;&lt;img&gt;\">\"&gt;&lt;img&gt;</a>"]]
             (shown datasource
                    {:source {:sql ["select cast(? as varchar) as name" "\"><img>"]}
                     :row-key [:name]
                     :columns [{:id :name :label "Name"}]}
                    {:cells {:name {:render (fn [{:keys [value]}]
                                              [:a {:title value} value])}}}))))))

(deftest mistakes-throw
  (databases/with-each
    (fn [datasource]
      (let [message (fn [column cells]
                      (try
                        (grid/make-grid {:label "Readings"
                                         :source {:table :readings}
                                         :columns [(merge {:id :id :label "ID"} column)]}
                                        {:datasource datasource :cells cells})
                        nil
                        (catch Exception error
                          (ex-message error))))]
        (are [expected column cells] (re-find expected (str (message column cells)))
          #":id has the :format \"yyyy\", which has no 0 or #" {:format "yyyy"} {}
          #":id has the :format \"0.0.0\", which does not suit" {:format "0.0.0"} {}
          #":day .* does not suit its type, :date" {:id :day :format "HH:mm"} {}
          #":day .* does not suit its type, :date" {:id :day :format "nonsense"} {}
          #":name is of the type :text, which cannot have a :format" {:id :name :format "0"} {}
          #":cells has :nme, which is not a column" {} {:nme {:render str}}
          #"the cell :id has no :render function" {} {:id {}}
          #"the cell :id has the unknown key :need" {} {:id {:render str :need #{:day}}}
          #"the cell :id needs :dya, which is neither" {} {:id {:render str :needs #{:dya}}})))))

(deftest a-page-has-events-of-its-own
  (databases/with-each
    (fn [datasource]
      (let [!opened (atom [])
            make-page-with (fn [client-events]
                             (grid/make-page {:grids {} :client-events client-events}))
            things (grid/make-grid {:label "Things"
                                    :source {:table :things}
                                    :row-key [:id]
                                    :columns [{:id :id :label "ID"}]}
                                   {:datasource datasource})]
        (browser/with-page
          {:all things}
          {:client-events {:shop/opened [[:id :int]]}
           :bthreads (fn [_request]
                       {:opened (b/on :shop/opened
                                      (fn [event] (swap! !opened conj event) nil))})}
          (fn [browser]
            (browser/wait-until-loaded browser :all)
            (doseq [event [{:type :shop/opened :id 7 :extra true}
                           {:type :shop/opened :id "x"}
                           {:type :shop/closed :id 7}
                           {:type :shop/opened :id 8}]]
              (browser/send! browser
                             {:type "data-grid.client/message"
                              :event (:pavlov-send (grid/send-on :click event))}))
            (is (browser/wait-for #(= [{:type :shop/opened :id 7}
                                       {:type :shop/opened :id 8}]
                                      @!opened)))))
        (testing "but none of the grid's or of Pavlov's"
          (is (make-page-with {:data-grid-demo/opened []}))
          (doseq [event-type [:opened :data-grid/condition-set
                              :data-grid.client/message
                              :pavlov.web.server/send-event
                              :tech.thomascothran.pavlov.bthread/x]]
            (is (thrown-with-msg? Exception #"needs a namespace of its own"
                                  (make-page-with {event-type []})))))))))
