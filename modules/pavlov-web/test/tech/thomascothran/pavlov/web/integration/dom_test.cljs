(ns tech.thomascothran.pavlov.web.integration.dom-test
  (:require [cljs.test :refer [async deftest is]]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.web.dom :as dom]
            [tech.thomascothran.pavlov.web.dom.interop :as interop]
            ["jsdom" :refer [JSDOM]]))

(defn- make-fake-timeouts
  []
  (let [!scheduled (atom [])
        !cleared (atom [])
        !next-id (atom 0)
        set-timeout! (fn [f ms]
                       (let [token (keyword (str "timer-" (swap! !next-id inc)))]
                         (swap! !scheduled conj {:token token
                                                 :f f
                                                 :ms ms})
                         token))
        clear-timeout! (fn [token]
                         (swap! !cleared conj token))]
    {:!scheduled !scheduled
     :!cleared !cleared
     :set-timeout! set-timeout!
     :clear-timeout! clear-timeout!}))

(defn- define-readonly!
  [obj property-name value]
  (js/Object.defineProperty obj
                            property-name
                            #js {:value value
                                 :configurable true}))

(defn- make-drag-data-transfer
  []
  #js {:dropEffect "move"
       :effectAllowed "move"
       :types #js ["text/plain" "application/x.pavlov-column"]
       :items #js [#js {:kind "string"
                        :type "text/plain"}
                  #js {:kind "string"
                       :type "application/x.pavlov-column"}]})

(deftest dom-namespace-loads
  (is true))

(deftest browser-collection-conversion-preserves-order-and-handles-nil
  (is (nil? (interop/collection-seq nil)))
  (is (= ["first" "second"]
         (vec (interop/collection-seq (js/Set. #js ["first" "second"]))))))

(deftest make-dom-op-bthread-sets-input-value-property
  (let [document (-> (JSDOM. "<input id=\"search\" value=\"before\">")
                     (.-window)
                     (.-document))
        input (.querySelector document "#search")
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.dom/op
                        :selector "#search"
                        :kind :set
                        :member "value"
                        :value "after"})
    (is (= "after" (.-value input)))))

(deftest make-dom-op-bthread-without-arguments-queries-the-global-document
  (let [document (-> (JSDOM. "<input id=\"search\" value=\"before\">")
                     (.-window)
                     (.-document))
        input (.querySelector document "#search")]
    (set! js/global.document document)
    (let [bthread (dom/make-dom-op-bthread)]
      (b/notify! bthread nil)
      (b/notify! bthread {:type :pavlov.web.dom/op
                          :selector "#search"
                          :kind :set
                          :member "value"
                          :value "after"})
      (is (= "after" (.-value input))))))

(def bad-method-op
  {:type :pavlov.web.dom/op
   :selector "#status"
   :kind :call
   :member "setAtribute"
   :args ["class" "ready"]})

(defn- set-status-op [value]
  {:type :pavlov.web.dom/op
   :selector "#status"
   :kind :set
   :member "textContent"
   :value value})

(defn- status-document []
  (-> (JSDOM. "<div id=\"status\">idle</div>")
      (.-window)
      (.-document)))

(defn- status-text [document]
  (.-textContent (.querySelector document "#status")))

(deftest make-dom-op-bthread-reports-failed-ops-and-runs-the-rest-of-the-batch
  (let [document (status-document)
        bad-selector-op (assoc (set-status-op "unused") :selector "#1-invalid")
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))
        _ (b/notify! bthread nil)
        bid (b/notify! bthread {:type :pavlov.web.dom/ops
                                :ops [bad-method-op
                                      bad-selector-op
                                      (set-status-op "ready")]})
        failure-event (first (:request bid))]
    (is (= "ready" (status-text document))
        "ops after a failed op should still run")
    (is (= :pavlov.web.dom/op-failed (:type failure-event)))
    (is (= [bad-method-op bad-selector-op]
           (mapv :op (:failures failure-event))))
    (is (every? #(seq (get-in % [:error :message]))
                (:failures failure-event)))
    (is (= #{:pavlov.web.dom/op :pavlov.web.dom/ops} (:block bid))
        "another op should not replace the failure before it is selected")))

(defn- console-lines
  "Call `f`, and return what it printed with console.log."
  [f]
  (let [!lines (atom [])
        original-log (.-log js/console)]
    (set! (.-log js/console) (fn [& args]
                               (swap! !lines conj (apply str args))))
    (try
      (f)
      (finally
        (set! (.-log js/console) original-log)))
    @!lines))

(deftest make-dom-op-bthread-does-not-log-ops
  (let [document (status-document)
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (is (= [] (console-lines #(b/notify! bthread (set-status-op "ready")))))))

(deftest make-dom-op-bthread-requests-nothing-when-every-op-succeeds
  (let [document (status-document)
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (is (= {:wait-on #{:pavlov.web.dom/op :pavlov.web.dom/ops}}
           (b/notify! bthread (set-status-op "ready"))))))

(defn- failure-messages
  [ops]
  (let [document (-> (JSDOM. "<div id=\"status\"></div><template id=\"t\"><p></p></template>")
                     (.-window)
                     (.-document))
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (->> (b/notify! bthread {:type :pavlov.web.dom/ops :ops ops})
         :request
         first
         :failures
         (mapv #(get-in % [:error :message])))))

(deftest mistyped-dom-ops-are-reported
  (let [fragment {:kind :instantiate-fragment
                  :source {:kind :template :selector "#t"}
                  :attach {:selector "#status"}}]
    (doseq [[expected op] [[#"Unknown DOM op kind.*sett" {:selector "#status" :kind :sett}]
                           [#"Unknown DOM op kind.*sett" {:selector "#missing" :kind :sett}]
                           [#"Unknown DOM op kind.*nil" {:selector "#status"}]
                           [#"Unknown fragment source kind.*tempalte"
                            (assoc-in fragment [:source :kind] :tempalte)]
                           [#"Unknown attach position.*apend"
                            (assoc-in fragment [:attach :position] :apend)]
                           [#"Unknown DOM op kind.*sett"
                            (assoc fragment :mutations [{:local-selector "p" :kind :sett}])]]]
      (let [messages (failure-messages [op])]
        (is (= 1 (count messages)) (pr-str op))
        (is (re-find expected (str (first messages))))))
    (is (= [] (failure-messages [fragment])))))

(deftest failed-dom-op-is-reported-before-later-ops-and-does-not-stop-them
  (async done
         (let [document (status-document)
               !selected (atom [])
               good-op (set-status-op "from bthread")
               program (bp/make-program!
                        {:dom-op (dom/make-dom-op-bthread #(.querySelectorAll document %))
                         ;; Outranks the failure event, so only a block can hold it back.
                         :other (b/bids [{:wait-on #{:start}}
                                         {:request #{bad-method-op}}
                                         {:priority 100
                                          :request #{good-op}}])}
                        {:subscribers
                         {:record (fn [event _]
                                    (swap! !selected conj (:type event)))}})]
           (bp/submit-event! program {:type :start})
           (js/setTimeout
            (fn []
              (is (= [:start
                      :pavlov.web.dom/op
                      :pavlov.web.dom/op-failed
                      :pavlov.web.dom/op]
                     @!selected))
              (is (= "from bthread" (status-text document)))
              (bp/submit-event! program (set-status-op "submitted later"))
              (js/setTimeout
               (fn []
                 (is (= "submitted later" (status-text document)))
                 (bp/stop! program)
                 (done))
               20))
            20))))

(deftest make-dom-op-bthread-calls-dom-method
  (let [document (-> (JSDOM. "<input id=\"search\">")
                     (.-window)
                     (.-document))
        input (.querySelector document "#search")
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.dom/op
                        :selector "#search"
                        :kind :call
                         :member "setAttribute"
                         :args ["data-state" "ready"]})
    (is (= "ready" (.getAttribute input "data-state")))))

(deftest make-dom-op-bthread-reorders-children-by-id
  (let [document (-> (JSDOM. (str "<table><tbody id=\"grid-body\">"
                                  "<tr id=\"row-2\"></tr>"
                                  "<tr id=\"row-1\"></tr>"
                                  "</tbody></table>"))
                     (.-window)
                     (.-document))
        tbody (.querySelector document "#grid-body")
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.dom/op
                        :selector "#grid-body"
                        :kind :reorder-children
                        :child-ids ["row-1" "row-2"]})
    (is (= ["row-1" "row-2"]
           (->> (interop/collection-seq (.querySelectorAll tbody "tr"))
                (map #(.getAttribute % "id")))))))

(defn- reorder-list
  "Run a `:reorder-children` op on a list, and return the list element."
  [list-html child-ids]
  (let [document (-> (JSDOM. (str "<ul id=\"list\">" list-html "</ul>"))
                     (.-window)
                     (.-document))
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.dom/op
                        :selector "#list"
                        :kind :reorder-children
                        :child-ids child-ids})
    (.querySelector document "#list")))

(deftest reorder-children-keeps-other-children-in-place
  (is (= (str "<li>Header</li> <li id=\"b\"></li><!--note-->"
              "<li id=\"x\"></li>text<li id=\"a\"></li><li id=\"c\"></li>")
         (.-innerHTML
          (reorder-list (str "<li>Header</li> <li id=\"a\"></li><!--note-->"
                             "<li id=\"x\"></li>text<li id=\"b\"></li><li id=\"c\"></li>")
                        ["b" "a"])))
      "children that are not listed or have no ID, text and comments all stay"))

(deftest reorder-children-moves-several-children
  (is (= "<li id=\"c\"></li><li id=\"a\"></li><li id=\"d\"></li><li id=\"b\"></li>"
         (.-innerHTML
          (reorder-list (str "<li id=\"a\"></li><li id=\"b\"></li>"
                             "<li id=\"c\"></li><li id=\"d\"></li>")
                        ["c" "a" "d" "b"])))))

(deftest reorder-children-ignores-unknown-and-repeated-ids
  (is (= "<li id=\"b\"></li><li id=\"a\"></li><li id=\"c\"></li>"
         (.-innerHTML
          (reorder-list "<li id=\"a\"></li><li id=\"b\"></li><li id=\"c\"></li>"
                        ["missing" "b" "a" "b"]))))
  (is (= "<li id=\"a\"></li>"
         (.-innerHTML (reorder-list "<li id=\"a\"></li>" [])))))

(deftest make-dom-op-bthread-runs-multiple-dom-ops-from-batched-event
  (let [document (-> (JSDOM. "<input id=\"search\" value=\"before\"><div id=\"status\">idle</div>")
                     (.-window)
                     (.-document))
        input (.querySelector document "#search")
        status (.querySelector document "#status")
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.dom/ops
                        :ops [{:selector "#search"
                               :kind :set
                               :member "value"
                               :value "after"}
                              {:selector "#status"
                               :kind :set
                               :member "textContent"
                               :value "loading"}
                              {:selector "#status"
                               :kind :set
                               :member "textContent"
                               :value "ready"}]})
     (is (= "after" (.-value input)))
     (is (= "ready" (.-textContent status)))))

(deftest make-dom-op-bthread-instantiates-template-fragment-from-batched-event
  (let [document (-> (JSDOM. (str "<ul id=\"task-list\"></ul>"
                                  "<template id=\"task-row-template\">"
                                  "<li class=\"task-row\">"
                                  "<span data-role=\"label\"></span>"
                                  "<span data-role=\"status\"></span>"
                                  "</li>"
                                  "</template>"))
                     (.-window)
                     (.-document))
        template (.querySelector document "#task-row-template")
        task-list (.querySelector document "#task-list")
        bthread (dom/make-dom-op-bthread #(.querySelectorAll document %))]
    (b/notify! bthread nil)
    (b/notify! bthread {:type :pavlov.web.dom/ops
                        :ops [{:kind :instantiate-fragment
                               :source {:kind :template
                                        :selector "#task-row-template"}
                               :mutations [{:local-selector "[data-role='label']"
                                            :kind :set
                                            :member "textContent"
                                            :value "Buy milk"}
                                           {:local-selector "[data-role='status']"
                                            :kind :call
                                            :member "setAttribute"
                                            :args ["data-state" "pending"]}]
                               :attach {:selector "#task-list"
                                        :position :append}}]})
    (is (= 1 (.-length (.querySelectorAll task-list ".task-row"))))
    (is (= "Buy milk"
           (.-textContent (.querySelector task-list "[data-role='label']"))))
    (is (= "pending"
           (.getAttribute (.querySelector task-list "[data-role='status']")
                          "data-state")))
    (is (= ""
           (.-textContent (.querySelector (.-content template)
                                          "[data-role='label']"))))))

(deftest make-dom-event-redirect-bthread-defaults-to-built-in-raw-dom-event-types-and-requests-retargeted-semantic-event-only-from-the-matching-keyword-valued-copied-pavlov-on-key
  (let [dom-event-types (into #{} (map (comp keyword #(str "dom/" %))) (keys dom/built-in-default-translators))
        bthread (dom/make-dom-event-redirect-bthread)
        incoming-event {:type :dom/click
                        :pavlov-on-click :task/save
                        :pavlov-on-input ":task/rename"
                        :dom/event-name "click"
                        :dom/target {:id "save"
                                     :tag "button"
                                     :type "button"}
                        :dom/matched {:id "action"
                                      :tag "section"}
                        :pavlov-entity-id "task-42"}
        init-bid (b/notify! bthread nil)
        bid (b/notify! bthread incoming-event)]
    (is (= {:wait-on dom-event-types}
           init-bid))
    (is (= {:wait-on dom-event-types
            :request #{{:type :task/save
                        :pavlov-on-click :task/save
                        :pavlov-on-input ":task/rename"
                        :dom/event-name "click"
                        :dom/target {:id "save"
                                     :tag "button"
                                     :type "button"}
                        :dom/matched {:id "action"
                                      :tag "section"}
                        :pavlov-entity-id "task-42"}}}
           bid))))

(deftest make-dom-event-redirect-bthread-emits-nothing-without-a-matching-copied-pavlov-on-key
  (let [dom-event-types (into #{} (map (comp keyword #(str "dom/" %))) (keys dom/built-in-default-translators))
        bthread (dom/make-dom-event-redirect-bthread)
        event-without-matching-key {:type :dom/input
                                    :dom/event-name "input"
                                    :dom/input {:name "task"
                                                :value "Buy milk"
                                                :target {:id "task"
                                                         :tag "input"
                                                         :type "text"}}
                                    :pavlov-input-scope "primary"}
        event-with-only-different-key {:type :dom/input
                                       :dom/event-name "input"
                :pavlov-on-click :task/save
                                       :dom/input {:name "task"
                                                   :value "Buy milk"
                                                   :target {:id "task"
                                                            :tag "input"
                                                            :type "text"}}
                                       :pavlov-input-scope "primary"}
         init-bid (b/notify! bthread nil)]
    (is (= {:wait-on dom-event-types}
           init-bid))
    (is (= {:wait-on dom-event-types}
           (b/notify! bthread event-without-matching-key)))
    (is (= {:wait-on dom-event-types}
           (b/notify! bthread event-with-only-different-key)))))

(deftest dom-events-are-redirected-while-an-earlier-redirect-is-blocked
  (let [!types (atom [])
        program (bp/make-program!
                 {:redirect (dom/make-dom-event-redirect-bthread)
                  :no-saving (b/scenario [{:block #{:task/save}
                                           :wait-on #{:task/saving-allowed}}])}
                 {:subscribers {:record (fn [event _]
                                          (swap! !types conj (:type event)))}})]
    (async done
           (doseq [semantic-type [:task/save :task/cancel :task/cancel]]
             (bp/submit-event! program {:type :dom/click
                                        :pavlov-on-click semantic-type}))
           (bp/submit-event! program {:type :task/saving-allowed})
           (js/setTimeout
            (fn []
              (is (= [:dom/click :dom/click :task/cancel :dom/click :task/cancel
                      :task/saving-allowed]
                     @!types)
                  "The blocked save neither hides later clicks nor happens late")
              (done))
            20))))

(deftest custom-dom-events-are-redirected-when-the-bthread-knows-them
  (let [window (.-window (JSDOM. (str "<button id=\"b\" pavlov-on-pointerdown=\":task/pressed\""
                                      " pavlov-on-click=\":task/clicked\"></button>")))
        document (.-document window)
        button (.querySelector document "#b")
        event-names (conj (:events dom/default-dom-opts) "pointerdown")
        bthread (dom/make-dom-event-redirect-bthread event-names)
        !requested (atom [])]
    (b/notify! bthread nil)
    (dom/attach-dom-events! {:root document
                             :events event-names
                             :translators {"pointerdown" (get dom/built-in-default-translators "click")}
                             :submit! (fn [event]
                                        (swap! !requested into
                                               (map :type (:request (b/notify! bthread event)))))})
    (.dispatchEvent button (new (.-Event window) "pointerdown" #js {:bubbles true}))
    (.click button)
    (is (= [:task/pressed :task/clicked] @!requested))))

(deftest attach-dom-events-delegates-configured-click-through-resolve-translator-and-submit
  (let [dom (JSDOM. "<div id=\"root\"><button id=\"save\">Save</button></div>")
        document (-> dom (.-window) (.-document))
        root (.querySelector document "#root")
        button (.querySelector document "#save")
        native-event (.createEvent document "Event")
        !calls (atom [])
        !submitted-events (atom [])
        resolved-context {:dom/event-name "click"
                          :matched-el button
                          :attr-name "pavlov-on-click"
                          :attr-value ":task/save"}
        resolve (fn [event]
                  (swap! !calls conj [:resolve event])
                  resolved-context)
        translator (fn [event context]
                     (swap! !calls conj [:translate event context])
                     {:type :task/save-clicked
                      :dom/id (.getAttribute button "id")})
        submit! (fn [event]
                  (swap! !calls conj [:submit event])
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent native-event "click" true true)
    (dom/attach-dom-events! {:root root
                             :root-node root
                             :events ["click"]
                             :resolve resolve
                             :translators {"click" translator}
                             :submit submit!
                             :submit! submit!})
    (.dispatchEvent button native-event)
    (is (= [[:resolve native-event]
            [:translate native-event resolved-context]
            [:submit {:type :task/save-clicked
                      :dom/id "save"}]]
           @!calls))
    (is (= [{:type :task/save-clicked
             :dom/id "save"}]
           @!submitted-events))))

(deftest attach-dom-events-ignores-configured-click-when-resolve-returns-nil
  (let [dom (JSDOM. "<div id=\"root\"><button id=\"save\">Save</button></div>")
        document (-> dom (.-window) (.-document))
        root (.querySelector document "#root")
        button (.querySelector document "#save")
        native-event (.createEvent document "Event")
        !calls (atom [])
        !submitted-events (atom [])
        resolve (fn [event]
                  (swap! !calls conj [:resolve event])
                  nil)
        translator (fn [event context]
                     (swap! !calls conj [:translate event context])
                     {:type :task/save-clicked})
        submit! (fn [event]
                  (swap! !calls conj [:submit event])
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent native-event "click" true true)
    (dom/attach-dom-events! {:root root
                             :root-node root
                             :events ["click"]
                             :resolve resolve
                             :translators {"click" translator}
                             :submit submit!
                             :submit! submit!})
    (.dispatchEvent button native-event)
    (is (= [[:resolve native-event]]
           @!calls))
    (is (= [] @!submitted-events))))

(deftest attach-dom-events-default-click-resolution-only-opts-in-through-pavlov-on-click-and-copies-it-to-the-raw-event
  (let [dom (JSDOM. (str "<div id=\"root\">"
                          "  <section id=\"action\""
                         "           pavlov-on-click=\":task/save\""
                         "           pavlov-entity-id=\"task-42\">"
                         "    <div id=\"ignored\" pavlov-on-input=\":task/rename\">"
                         "      <button id=\"save\"><span id=\"label\">Save</span></button>"
                         "    </div>"
                         "  </section>"
                         "</div>"))
        document (-> dom (.-window) (.-document))
        root (.querySelector document "#root")
        label (.querySelector document "#label")
        native-event (.createEvent document "Event")
        !submitted-events (atom [])
        translator (fn [_ context]
                     {:type :dom/click
                       :dom/event-name (:dom/event-name context)
                       :matched-el-id (.getAttribute (:matched-el context) "id")
                       :attr-name (:attr-name context)
                       :attr-value (:attr-value context)
                       :pavlov-on-click (:pavlov-on-click context)
                       :pavlov-entity-id (:pavlov-entity-id context)})
         submit! (fn [event]
                   (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent native-event "click" true true)
    (dom/attach-dom-events! {:root root
                             :events ["click"]
                             :translators {"click" translator}
                             :submit! submit!})
    (.dispatchEvent label native-event)
     (is (= [{:type :dom/click
              :dom/event-name "click"
              :matched-el-id "action"
              :attr-name "pavlov-on-click"
              :attr-value ":task/save"
              :pavlov-on-click ":task/save"
               :pavlov-entity-id "task-42"}]
            @!submitted-events))))

(deftest attach-dom-events-default-click-resolution-captures-elements-in-dom-order-with-pavlov-attrs-and-input-values
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <section id=\"grid\""
                         "           pavlov-on-click=\":grid/sort-clicked\""
                         "           pavlov-grid-id=\"telemetry\""
                         "           pavlov-capture-selector=\"#grid-filter, #grid-body > [data-grid-row], #grid-body > [data-grid-row] > [pavlov-latency-sort-value]\">"
                         "    <input id=\"grid-filter\""
                         "           type=\"text\""
                         "           value=\"syn\""
                         "           pavlov-filter-key=\"node-id\">"
                         "    <table><tbody id=\"grid-body\">"
                         "      <tr id=\"row-1\" data-grid-row>"
                         "        <td>SYNTH-NODE-001</td>"
                         "        <td pavlov-latency-sort-value=\"0.82\">0.82 ms</td>"
                         "      </tr>"
                         "      <tr id=\"row-2\" data-grid-row>"
                         "        <td>SYNTH-NODE-042</td>"
                         "        <td pavlov-latency-sort-value=\"12.5\">12.5 ms</td>"
                         "      </tr>"
                         "    </tbody></table>"
                         "    <button id=\"sort\" type=\"button\">Sort</button>"
                         "  </section>"
                         "</div>"))
        document (-> dom (.-window) (.-document))
        root (.querySelector document "#root")
        button (.querySelector document "#sort")
        native-event (.createEvent document "Event")
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent native-event "click" true true)
    (dom/attach-dom-events! {:root root
                             :events ["click"]
                             :submit! submit!})
    (.dispatchEvent button native-event)
    (is (= [{:type :dom/click
             :dom/event-name "click"
             :pavlov-on-click :grid/sort-clicked
             :pavlov-grid-id "telemetry"
             :pavlov-capture-selector "#grid-filter, #grid-body > [data-grid-row], #grid-body > [data-grid-row] > [pavlov-latency-sort-value]"
             :dom/target {:id "sort"
                          :tag "button"
                          :type "button"}
             :dom/matched {:id "grid"
                           :tag "section"}
             :dom/children [{:id "grid-filter"
                             :tag "input"
                             :type "text"
                             :dom/value "syn"
                             :pavlov-filter-key "node-id"}
                            {:id "row-1"
                             :tag "tr"}
                            {:id ""
                             :tag "td"
                             :pavlov-latency-sort-value "0.82"}
                            {:id "row-2"
                             :tag "tr"}
                            {:id ""
                             :tag "td"
                             :pavlov-latency-sort-value "12.5"}]}]
           @!submitted-events))))

(deftest attach-dom-events-default-click-resolution-captures-elements-from-root-scoped-selector
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <section id=\"grid\">"
                         "    <button id=\"sort\""
                          "            type=\"button\""
                          "            pavlov-on-click=\":grid/sort-clicked\""
                          "            pavlov-grid-id=\"telemetry\""
                         "            pavlov-capture-selector=\"#grid-body > [data-grid-row], #grid-body > [data-grid-row] > [pavlov-node-id-sort-value]\">Sort</button>"
                          "    <table><tbody id=\"grid-body\">"
                         "      <tr id=\"row-2\" data-grid-row>"
                         "        <td pavlov-node-id-sort-value=\"SYNTH-NODE-042\">SYNTH-NODE-042</td>"
                         "      </tr>"
                         "      <tr id=\"row-1\" data-grid-row>"
                         "        <td pavlov-node-id-sort-value=\"SYNTH-NODE-001\">SYNTH-NODE-001</td>"
                         "      </tr>"
                         "    </tbody></table>"
                         "  </section>"
                         "</div>"))
        document (-> dom (.-window) (.-document))
        root (.querySelector document "#root")
        button (.querySelector document "#sort")
        native-event (.createEvent document "Event")
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent native-event "click" true true)
    (dom/attach-dom-events! {:root root
                             :events ["click"]
                             :submit! submit!})
    (.dispatchEvent button native-event)
    (is (= [{:id "row-2"
             :tag "tr"}
            {:id ""
             :tag "td"
             :pavlov-node-id-sort-value "SYNTH-NODE-042"}
            {:id "row-1"
             :tag "tr"}
            {:id ""
             :tag "td"
             :pavlov-node-id-sort-value "SYNTH-NODE-001"}]
           (:dom/children (first @!submitted-events))))))

(deftest attach-dom-events-default-resolution-supports-custom-attr-prefix
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <input id=\"task\""
                         "         name=\"task\""
                         "         value=\"Buy milk\""
                         "         bp-on-input=\":task-form/input-changed\""
                         "         bp-input-scope=\"primary\">"
                         "</div>"))
        document (-> dom (.-window) (.-document))
        root (.querySelector document "#root")
        input (.querySelector document "#task")
        native-event (.createEvent document "Event")
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent native-event "input" true true)
    (dom/attach-dom-events! {:root root
                             :events ["input"]
                             :attr-prefix "bp"
                             :submit! submit!})
    (.dispatchEvent input native-event)
    (is (= [{:type :dom/input
             :dom/event-name "input"
             :bp-on-input :task-form/input-changed
             :bp-input-scope "primary"
             :dom/input {:name "task"
                         :value "Buy milk"
                         :target {:id "task"
                                  :tag "input"
                                  :type "text"}}}]
           @!submitted-events))))

(deftest attach-dom-events-uses-default-change-reset-and-keydown-listeners-and-translators
  (let [dom (JSDOM. (str "<div id=\"root\">"
         "  <form id=\"task-form\""
         "        pavlov-on-reset=\":task-form/reset\""
         "        pavlov-form-id=\"task-form\">"
                         "    <input id=\"task\""
                         "           name=\"task\""
                         "           type=\"text\""
                         "           value=\"Buy milk\""
         "           pavlov-on-change=\":task-form/input-changed\""
         "           pavlov-input-scope=\"primary\">"
                         "    <button name=\"intent\" value=\"clear\" type=\"reset\">Reset</button>"
                         "  </form>"
         "  <section id=\"shortcut-scope\""
         "           pavlov-on-keydown=\":task-form/shortcut\""
         "           pavlov-shortcut-scope=\"task-form\">"
                         "    <input id=\"shortcut-target\" name=\"shortcut\" type=\"text\">"
                         "  </section>"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        task-input (.querySelector document "#task")
        form (.querySelector document "#task-form")
        shortcut-scope (.querySelector document "#shortcut-scope")
        shortcut-target (.querySelector document "#shortcut-target")
        change-event (.createEvent document "Event")
        reset-event (.createEvent document "Event")
        keydown-event (new (.-KeyboardEvent window)
                           "keydown"
                           #js {:bubbles true
                                :key "Enter"
                                :code "Enter"
                                :altKey false
                                :ctrlKey true
                                :metaKey false
                                :shiftKey true
                                :repeat false})
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (.initEvent change-event "change" true true)
    (.initEvent reset-event "reset" true true)
    (dom/attach-dom-events! {:root root
                             :submit! submit!})
    (.dispatchEvent task-input change-event)
    (.dispatchEvent form reset-event)
    (.dispatchEvent shortcut-target keydown-event)
     (is (= [{:type :dom/change
               :dom/event-name "change"
               :pavlov-on-change :task-form/input-changed
               :pavlov-input-scope "primary"
               :dom/input {:name "task"
                           :value "Buy milk"
                           :target {:id "task"
                                    :tag "input"
                                    :type "text"}}}
              {:type :dom/reset
               :dom/event-name "reset"
               :pavlov-on-reset :task-form/reset
               :pavlov-form-id "task-form"
               :dom/form {:values {:task "Buy milk"}}}
              {:type :dom/keydown
               :dom/event-name "keydown"
               :pavlov-on-keydown :task-form/shortcut
               :pavlov-shortcut-scope "task-form"
               :dom/target {:id "shortcut-target"
                            :tag "input"
                            :type "text"}
               :dom/matched {:id "shortcut-scope"
                             :tag "section"}
              :dom/key {:key "Enter"
                        :code "Enter"
                        :alt? false
                        :ctrl? true
                        :meta? false
                        :shift? true
                        :repeat? false
                        :composing? false}}]
           @!submitted-events))))

(deftest attach-dom-events-default-submit-prevents-default-for-opted-in-form-submits
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <form id=\"task-form\""
                         "        pavlov-on-submit=\":task-form/submitted\""
                         "        pavlov-form-id=\"task-form\">"
                         "    <input name=\"task\" value=\"Buy milk\">"
                         "    <button id=\"save\" type=\"submit\">Save</button>"
                         "  </form>"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        form (.querySelector document "#task-form")
        submit-event (new (.-Event window)
                          "submit"
                          #js {:bubbles true
                               :cancelable true})
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (dom/attach-dom-events! {:root root
                             :submit! submit!})
    (is (false? (.dispatchEvent form submit-event)))
    (is (true? (.-defaultPrevented submit-event)))
    (is (= [{:type :dom/submit
             :dom/event-name "submit"
             :pavlov-on-submit :task-form/submitted
             :pavlov-form-id "task-form"
             :dom/form {:values {:task "Buy milk"}}}]
           @!submitted-events))))

(defn- default-prevented-by-event-name
  "Dispatch click, submit, dragover and drop at an element that opts in to all
  four, and return whether each had its default action prevented."
  [prevent-default?]
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <form id=\"task-form\""
                         "        pavlov-on-click=\":task-form/clicked\""
                         "        pavlov-on-submit=\":task-form/submitted\""
                         "        pavlov-on-dragover=\":task-form/dragged-over\""
                         "        pavlov-on-drop=\":task-form/dropped\">"
                         "  </form>"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        form (.querySelector document "#task-form")]
    (set! js/global.document document)
    (dom/attach-dom-events! {:root (.querySelector document "#root")
                             :submit! (fn [_event] nil)
                             :prevent-default? prevent-default?})
    (into {}
          (map (fn [event-name]
                 (let [event (new (.-MouseEvent window)
                                  event-name
                                  #js {:bubbles true
                                       :cancelable true})]
                   (define-readonly! event "dataTransfer" (make-drag-data-transfer))
                   (.dispatchEvent form event)
                   [event-name (.-defaultPrevented event)])))
          ["click" "submit" "dragover" "drop"])))

(deftest attach-dom-events-merges-prevent-default-rules-with-the-defaults
  (is (= {"click" true "submit" true "dragover" true "drop" true}
         (default-prevented-by-event-name {"click" (constantly true)}))
      "adding a rule should keep the default submit and drop handling"))

(deftest attach-dom-events-prevent-default-rules-override-the-defaults
  (is (= {"click" false "submit" false "dragover" true "drop" true}
         (default-prevented-by-event-name {"submit" (constantly false)}))
      "a default can still be turned off for one event"))

(deftest attach-dom-events-default-dragover-prevents-default-for-opted-in-drop-targets
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <section id=\"drop-zone\""
                         "           pavlov-on-dragover=\":grid/column-drag-over\""
                         "           pavlov-column-id=\"beans\">"
                         "    <button id=\"beans\" type=\"button\">Beans</button>"
                         "  </section>"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        button (.querySelector document "#beans")
        dragover-event (new (.-MouseEvent window)
                            "dragover"
                            #js {:bubbles true
                                 :cancelable true
                                 :clientX 225
                                 :clientY 31
                                 :altKey true
                                 :ctrlKey false
                                 :metaKey false
                                 :shiftKey true})
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (define-readonly! dragover-event "dataTransfer" (make-drag-data-transfer))
    (dom/attach-dom-events! {:root root
                             :submit! submit!})
    (is (false? (.dispatchEvent button dragover-event)))
    (is (true? (.-defaultPrevented dragover-event)))
    (is (= [{:type :dom/dragover
             :dom/event-name "dragover"
             :pavlov-on-dragover :grid/column-drag-over
             :pavlov-column-id "beans"
             :dom/target {:id "beans"
                          :tag "button"
                          :type "button"}
             :dom/matched {:id "drop-zone"
                           :tag "section"}
             :dom/drag {:client-x 225
                        :client-y 31
                        :alt? true
                        :ctrl? false
                        :meta? false
                        :shift? true
                        :drop-effect "move"
                        :effect-allowed "move"
                        :types ["text/plain" "application/x.pavlov-column"]
                        :items [{:kind "string"
                                 :type "text/plain"}
                                {:kind "string"
                                 :type "application/x.pavlov-column"}]}}]
           @!submitted-events))))

(deftest attach-dom-events-default-drop-prevents-default-for-opted-in-drop-targets
  (let [dom (JSDOM. (str "<div id=\"root\">"
                         "  <section id=\"drop-zone\">"
                         "    <button id=\"beans\""
                         "            type=\"button\""
                         "            pavlov-on-drop=\":grid/column-dropped\""
                         "            pavlov-column-id=\"beans\">Beans</button>"
                         "  </section>"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        button (.querySelector document "#beans")
        drop-event (new (.-MouseEvent window)
                        "drop"
                        #js {:bubbles true
                             :cancelable true
                             :clientX 248
                             :clientY 28
                             :altKey false
                             :ctrlKey false
                             :metaKey false
                             :shiftKey true})
        !submitted-events (atom [])
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (define-readonly! drop-event "dataTransfer" (make-drag-data-transfer))
    (dom/attach-dom-events! {:root root
                             :submit! submit!})
    (is (false? (.dispatchEvent button drop-event)))
    (is (true? (.-defaultPrevented drop-event)))
    (is (= [{:type :dom/drop
             :dom/event-name "drop"
             :pavlov-on-drop :grid/column-dropped
             :pavlov-column-id "beans"
             :dom/target {:id "beans"
                          :tag "button"
                          :type "button"}
             :dom/matched {:id "beans"
                           :tag "button"}
             :dom/drag {:client-x 248
                        :client-y 28
                        :alt? false
                        :ctrl? false
                        :meta? false
                        :shift? true
                        :drop-effect "move"
                        :effect-allowed "move"
                        :types ["text/plain" "application/x.pavlov-column"]
                        :items [{:kind "string"
                                 :type "text/plain"}
                                {:kind "string"
                                 :type "application/x.pavlov-column"}]}}]
           @!submitted-events))))

(deftest attach-dom-events-uses-the-event-scheduler-for-debounced-input-events
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        dom (JSDOM. (str "<div id=\"root\">"
                         "  <input id=\"task\""
                         "         name=\"task\""
                         "         value=\"Buy milk\""
                         "         pavlov-on-input=\":task-form/input-changed\""
                         "         pavlov-input-debounce-ms=\"10\">"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        input (.querySelector document "#task")
        input-event (new (.-Event window) "input" #js {:bubbles true})
        !translated (atom [])
        !submitted-events (atom [])
        translator (fn [event context]
                     (swap! !translated conj [event context])
                     {:type :task-form/debounced-input
                      :value (.-value (.-target event))
                      :semantic-target (:pavlov-on-input context)
                      :debounce-ms (:pavlov-input-debounce-ms context)})
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (dom/attach-dom-events! {:root root
                             :events ["input"]
                             :translators {"input" translator}
                             :set-timeout! set-timeout!
                             :clear-timeout! clear-timeout!
                             :submit! submit!})
    (.dispatchEvent input input-event)
    (is (= [] @!translated))
    (is (= [] @!submitted-events))
    (is (= [{:token :timer-1
             :f (:f (first @!scheduled))
             :ms 10}]
           @!scheduled))
    (is (fn? (:f (first @!scheduled))))
    (is (= [] @!cleared))
    ((:f (first @!scheduled)))
    (is (= 1 (count @!translated)))
    (is (= [{:type :task-form/debounced-input
             :value "Buy milk"
             :semantic-target ":task-form/input-changed"
             :debounce-ms "10"}]
           @!submitted-events))))

(deftest attach-dom-events-debounced-input-keeps-only-the-latest-event
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        dom (JSDOM. (str "<div id=\"root\">"
                         "  <input id=\"task\""
                         "         name=\"task\""
                         "         pavlov-on-input=\":task-form/input-changed\""
                         "         pavlov-input-debounce-ms=\"10\">"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        input (.querySelector document "#task")
        first-event (new (.-CustomEvent window) "input" #js {:bubbles true
                                                               :detail "Buy"})
        second-event (new (.-CustomEvent window) "input" #js {:bubbles true
                                                                :detail "Buy milk"})
        !translated (atom [])
        !submitted-events (atom [])
        translator (fn [event context]
                     (swap! !translated conj [event context])
                     {:type :task-form/debounced-input
                      :value (.-detail event)})
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (dom/attach-dom-events! {:root root
                             :events ["input"]
                             :translators {"input" translator}
                             :set-timeout! set-timeout!
                             :clear-timeout! clear-timeout!
                             :submit! submit!})
    (.dispatchEvent input first-event)
    (.dispatchEvent input second-event)
    (is (= [:timer-1]
           @!cleared))
    (is (= 2
           (count @!scheduled)))
    (is (= [] @!translated))
    (is (= [] @!submitted-events))
    ((:f (second @!scheduled)))
    (is (= [[second-event {:dom/event-name "input"
                           :matched-el input
                           :attr-name "pavlov-on-input"
                           :attr-value ":task-form/input-changed"
                           :pavlov-on-input ":task-form/input-changed"
                           :pavlov-input-debounce-ms "10"}]]
           @!translated))
    (is (= [{:type :task-form/debounced-input
             :value "Buy milk"}]
           @!submitted-events))))

(deftest attach-dom-events-throttled-input-delivers-the-first-then-the-latest-event
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        dom (JSDOM. (str "<div id=\"root\">"
                         "  <input id=\"task\""
                         "         name=\"task\""
                         "         pavlov-on-input=\":task-form/input-changed\""
                         "         pavlov-input-throttle-ms=\"10\">"
                         "</div>"))
        window (.-window dom)
        document (.-document window)
        root (.querySelector document "#root")
        input (.querySelector document "#task")
        first-event (new (.-CustomEvent window) "input" #js {:bubbles true
                                                               :detail "Buy"})
        second-event (new (.-CustomEvent window) "input" #js {:bubbles true
                                                                :detail "Buy milk"})
        third-event (new (.-CustomEvent window) "input" #js {:bubbles true
                                                               :detail "Buy milk now"})
        !translated (atom [])
        !submitted-events (atom [])
        translator (fn [event context]
                     (swap! !translated conj [event context])
                     {:type :task-form/throttled-input
                      :value (.-detail event)})
        submit! (fn [event]
                  (swap! !submitted-events conj event))]
    (set! js/global.document document)
    (dom/attach-dom-events! {:root root
                             :events ["input"]
                             :translators {"input" translator}
                             :set-timeout! set-timeout!
                             :clear-timeout! clear-timeout!
                             :submit! submit!})
    (.dispatchEvent input first-event)
    (is (= 1 (count @!translated)))
    (is (= [{:type :task-form/throttled-input
             :value "Buy"}]
           @!submitted-events))
    (is (= [{:token :timer-1
             :f (:f (first @!scheduled))
             :ms 10}]
           @!scheduled))
    (.dispatchEvent input second-event)
    (is (= 1 (count @!translated)))
    (is (= [{:type :task-form/throttled-input
             :value "Buy"}]
           @!submitted-events))
    (is (= [] @!cleared))
    (.dispatchEvent input third-event)
    ((:f (first @!scheduled)))
    (is (= 2 (count @!translated)))
    (is (= [{:type :task-form/throttled-input
             :value "Buy"}
            {:type :task-form/throttled-input
             :value "Buy milk now"}]
           @!submitted-events))))

(defn- attach-forms
  "Attach DOM events to a page with `html`. Submitting a form clears its
  fields. Return functions to detach, type in a field, submit a form and fire
  every timer that was not cleared, and the submitted events as `[type value]`."
  [html]
  (let [{:keys [!scheduled !cleared set-timeout! clear-timeout!]} (make-fake-timeouts)
        window (.-window (JSDOM. (str "<div id=\"root\">" html "</div>")))
        document (.-document window)
        !events (atom [])
        submit! (fn [event]
                  (swap! !events conj
                         [(:type event) (or (get-in event [:dom/input :value])
                                            (get-in event [:dom/form :values]))])
                  (when (= :dom/submit (:type event))
                    (doseq [field (interop/collection-seq (.querySelectorAll document "input"))]
                      (set! (.-value field) ""))))
        detach! (dom/attach-dom-events! {:root (.querySelector document "#root")
                                         :set-timeout! set-timeout!
                                         :clear-timeout! clear-timeout!
                                         :submit! submit!})]
    {:!events !events
     :!scheduled !scheduled
     :!cleared !cleared
     :detach! detach!
     :type! (fn [selector value]
              (let [field (.querySelector document selector)]
                (set! (.-value field) value)
                (.dispatchEvent field (new (.-Event window) "input" #js {:bubbles true}))))
     :submit-form! (fn [selector]
                     (.dispatchEvent (.querySelector document selector)
                                     (new (.-Event window) "submit"
                                          #js {:bubbles true :cancelable true})))
     :fire-timers! (fn []
                     (doseq [{:keys [token f]} @!scheduled]
                       (when-not (some #(= token %) @!cleared)
                         (f))))}))

(deftest detaching-stops-dom-events-and-drops-waiting-ones
  (let [{:keys [!events !scheduled !cleared detach! type! submit-form! fire-timers!]}
        (attach-forms (str "<form id=\"f\" pavlov-on-submit=\"saved\">"
                           "<input id=\"a\" pavlov-on-input=\"typed\""
                           " pavlov-input-debounce-ms=\"10\">"
                           "<input id=\"b\" pavlov-on-input=\"typed\""
                           " pavlov-input-throttle-ms=\"10\"></form>"))]
    (type! "#a" "debounced")
    (type! "#b" "sent")
    (type! "#b" "throttled")
    (detach!)
    (is (= (set (map :token @!scheduled)) (set @!cleared)))
    (fire-timers!)
    (type! "#a" "later")
    (submit-form! "#f")
    (is (= [[:dom/input "sent"]] @!events))
    (is (nil? (detach!)) "detaching again does nothing")))

(deftest detaching-leaves-other-listeners-on-the-same-root
  (let [window (.-window (JSDOM. "<div id=\"root\"><button pavlov-on-click=\"x\"></button></div>"))
        document (.-document window)
        !events (atom [])
        attach! (fn [id]
                  (dom/attach-dom-events! {:root (.querySelector document "#root")
                                           :submit! (fn [_] (swap! !events conj id))}))
        detach-first! (attach! :first)]
    (attach! :second)
    (detach-first!)
    (.click (.querySelector document "button"))
    (is (= [:second] @!events))))

(deftest waiting-debounced-input-is-sent-once-before-its-forms-submit
  (let [{:keys [!events type! submit-form! fire-timers!]}
        (attach-forms (str "<form id=\"f\" pavlov-on-submit=\"saved\">"
                           "<input id=\"a\" name=\"a\" pavlov-on-input=\"typed\""
                           " pavlov-input-debounce-ms=\"10\">"
                           "<input id=\"b\" name=\"b\" pavlov-on-input=\"typed\""
                           " pavlov-input-debounce-ms=\"10\"></form>"))
        expected [[:dom/input "second"]
                  [:dom/input "first, changed"]
                  [:dom/submit {:a "first, changed" :b "second"}]]]
    (type! "#a" "first")
    (type! "#b" "second")
    (type! "#a" "first, changed")
    (is (= [] @!events))
    (submit-form! "#f")
    (is (= expected @!events)
        "in the order they were typed")
    (fire-timers!)
    (is (= expected @!events))))

(deftest waiting-throttled-input-is-sent-once-before-its-forms-submit
  (let [{:keys [!events type! submit-form! fire-timers!]}
        (attach-forms (str "<form id=\"f\" pavlov-on-submit=\"saved\">"
                           "<input id=\"a\" name=\"a\" pavlov-on-input=\"typed\""
                           " pavlov-input-throttle-ms=\"10\"></form>"))
        expected [[:dom/input "c"]
                  [:dom/input "cat"]
                  [:dom/submit {:a "cat"}]]]
    (run! #(type! "#a" %) ["c" "ca" "cat"])
    (submit-form! "#f")
    (is (= expected @!events))
    (fire-timers!)
    (is (= expected @!events))))

(deftest submitting-a-form-does-not-send-input-waiting-outside-it
  (let [{:keys [!events type! submit-form! fire-timers!]}
        (attach-forms (str "<form id=\"f\" pavlov-on-submit=\"saved\"></form>"
                           "<form><input id=\"other\" pavlov-on-input=\"typed\""
                           " pavlov-input-debounce-ms=\"10\"></form>"
                           "<input id=\"loose\" pavlov-on-input=\"typed\""
                           " pavlov-input-debounce-ms=\"10\">"))]
    (type! "#other" "x")
    (type! "#loose" "y")
    (submit-form! "#f")
    (is (= [[:dom/submit {}]] @!events))
    (fire-timers!)
    (is (= 3 (count @!events)))))

(deftest input-placed-outside-its-form-is-sent-before-the-submit
  (let [{:keys [!events type! submit-form!]}
        (attach-forms (str "<form id=\"f\" pavlov-on-submit=\"saved\"></form>"
                           "<input id=\"a\" name=\"a\" form=\"f\" pavlov-on-input=\"typed\""
                           " pavlov-input-debounce-ms=\"10\">"))]
    (type! "#a" "x")
    (submit-form! "#f")
    (is (= [[:dom/input "x"] [:dom/submit {:a "x"}]] @!events))))

(deftest default-input-translator-includes-minimal-target-identity-for-text-input-events
  (let [document (-> (JSDOM. "<input id=\"task\" name=\"task\" value=\"Buy milk\">")
                     (.-window)
                     (.-document))
        input (.querySelector document "#task")
        native-event (.createEvent document "Event")
         context {:dom/event-name "input"
                  :pavlov-on-input ":task-form/input-changed"
                  :pavlov-input-scope "primary"}
        input-translator (get dom/built-in-default-translators "input")]
    (.initEvent native-event "input" true true)
    (.dispatchEvent input native-event)
    (is (= {:type :dom/input
            :dom/event-name "input"
             :pavlov-on-input :task-form/input-changed
            :pavlov-input-scope "primary"
            :dom/input {:name "task"
                        :value "Buy milk"
                        :target {:id "task"
                                 :tag "input"
                                 :type "text"}}}
           (input-translator native-event context)))))

(deftest default-input-translator-includes-checked-state-for-checkbox-input-events
  (let [document (-> (JSDOM. "<input id=\"done\" name=\"done\" type=\"checkbox\" value=\"yes\" checked>")
                     (.-window)
                     (.-document))
        input (.querySelector document "#done")
        native-event (.createEvent document "Event")
        context {:dom/event-name "input"
             :pavlov-on-input :task-form/input-changed
                 :pavlov-input-scope "primary"}
        input-translator (get dom/built-in-default-translators "input")]
    (.initEvent native-event "input" true true)
    (.dispatchEvent input native-event)
    (is (= {:type :dom/input
            :dom/event-name "input"
             :pavlov-on-input :task-form/input-changed
            :pavlov-input-scope "primary"
            :dom/input {:name "done"
                        :value "yes"
                        :checked? true
                        :target {:id "done"
                                 :tag "input"
                                 :type "checkbox"}}}
           (input-translator native-event context)))))

(deftest default-submit-translator-serializes-simple-form-values-but-excludes-named-submit-buttons
  (let [document (-> (JSDOM. (str "<form id=\"task-form\">"
                                  "  <input name=\"task\" value=\"Buy milk\">"
                                  "  <input name=\"priority\" value=\"high\">"
                                  "  <button name=\"intent\" value=\"save\" type=\"submit\">Save</button>"
                                  "</form>"))
                     (.-window)
                     (.-document))
        form (.querySelector document "#task-form")
        native-event (.createEvent document "Event")
         context {:dom/event-name "submit"
             :pavlov-on-submit :task-form/submitted
                  :pavlov-form-id "task-form"}
        submit-translator (get dom/built-in-default-translators "submit")]
    (.initEvent native-event "submit" true true)
    (.dispatchEvent form native-event)
    (is (= {:type :dom/submit
            :dom/event-name "submit"
             :pavlov-on-submit :task-form/submitted
            :pavlov-form-id "task-form"
            :dom/form {:values {:task "Buy milk"
                                :priority "high"}}}
           (submit-translator native-event context)))))

(defn- form-values
  "The values `event-name` reports for a form with these controls."
  ([controls-html]
   (form-values "submit" controls-html))
  ([event-name controls-html]
   (let [window (.-window (JSDOM. (str "<form>" controls-html "</form>")))
         form (.querySelector (.-document window) "form")
         event (new (.-Event window) event-name)
         translator (get dom/built-in-default-translators event-name)]
     (.dispatchEvent form event)
     (get-in (translator event {:dom/event-name event-name})
             [:dom/form :values]))))

(deftest form-values-put-every-checkbox-in-a-vector
  (is (= {:consent []}
         (form-values "<input type='checkbox' name='consent' value='yes'>"))
      "an unticked checkbox has no value")
  (is (= {:consent ["yes"]}
         (form-values "<input type='checkbox' name='consent' value='yes' checked>"))
      "a lone checkbox has the same shape as a group")
  (is (= {:tag ["a" "b"]}
         (form-values (str "<input type='checkbox' name='tag' value='a' checked>"
                           "<input type='checkbox' name='tag' value='b' checked>"
                           "<input type='checkbox' name='tag' value='c'>")))))

(deftest form-values-use-a-vector-when-a-name-can-have-several-values
  (let [sizes (fn [selected]
                (str "<select name='size' multiple>"
                     "<option value='s'>S</option>"
                     "<option value='m' " selected ">M</option>"
                     "<option value='l' " selected ">L</option>"
                     "</select>"))]
    (is (= {:size []} (form-values (sizes ""))))
    (is (= {:size ["m" "l"]} (form-values (sizes "selected")))))
  (is (= {:phone ["555-1" ""]}
         (form-values (str "<input name='phone' value='555-1'>"
                           "<input name='phone' value=''>")))))

(deftest form-values-stay-plain-when-a-name-has-one-value
  (is (= {:plan "free"}
         (form-values (str "<input type='radio' name='plan' value='free' checked>"
                           "<input type='radio' name='plan' value='pro'>")))
      "radio buttons share a name but only one can be picked")
  (is (= {}
         (form-values (str "<input type='radio' name='plan' value='free'>"
                           "<input type='radio' name='plan' value='pro'>"))))
  (is (= {:email "a@b.c" :notes "hi" :size "m"}
         (form-values (str "<input name='email' value='a@b.c'>"
                           "<textarea name='notes'>hi</textarea>"
                           "<select name='size'>"
                           "<option value='s'>S</option>"
                           "<option value='m' selected>M</option>"
                           "</select>")))))

(deftest form-values-leave-out-controls-a-browser-would-not-submit
  (is (= {:email "a@b.c"}
         (form-values (str "<input name='email' value='a@b.c'>"
                           "<input name='off' value='x' disabled>"
                           "<input type='checkbox' name='off-box' value='x' checked disabled>"
                           "<fieldset name='group' disabled><input name='inside' value='x'></fieldset>"
                           "<button type='button' name='helper' value='x'>Help</button>"
                           "<input type='button' name='helper-2' value='x'>"
                           "<output name='total'>5</output>"
                           "<input value='unnamed'>"))))
  (is (= {:phone ["555-2"]}
         (form-values (str "<input name='phone' value='555-1' disabled>"
                           "<input name='phone' value='555-2'>")))
      "disabling one of several controls should not change the shape"))

(deftest form-values-keep-file-inputs-as-strings
  (is (= {:cv ""}
         (form-values "<input type='file' name='cv'>"))))

(deftest reset-reports-form-values-in-the-same-shape
  (is (= {:tag ["a"]}
         (form-values "reset"
                      (str "<input type='checkbox' name='tag' value='a' checked>"
                           "<button name='intent' value='save'>Save</button>")))))

(deftest default-submit-translator-includes-submitter-identity-without-changing-form-values
  (let [document (-> (JSDOM. (str "<form id=\"task-form\">"
                                  "  <input name=\"task\" value=\"Buy milk\">"
                                  "  <input name=\"priority\" value=\"high\">"
                                  "  <button id=\"save\" name=\"intent\" value=\"save\" type=\"submit\">Save</button>"
                                  "</form>"))
                     (.-window)
                     (.-document))
        form (.querySelector document "#task-form")
        submitter (.querySelector document "#save")
        native-event (.createEvent document "Event")
        context {:dom/event-name "submit"
             :pavlov-on-submit :task-form/submitted
                 :pavlov-form-id "task-form"}
        submit-translator (get dom/built-in-default-translators "submit")]
    (.initEvent native-event "submit" true true)
    (js/Object.defineProperty native-event
                              "submitter"
                              #js {:value submitter
                                   :configurable true})
    (.dispatchEvent form native-event)
    (is (= {:type :dom/submit
            :dom/event-name "submit"
             :pavlov-on-submit :task-form/submitted
            :pavlov-form-id "task-form"
            :dom/form {:values {:task "Buy milk"
                                :priority "high"}
                       :submitter {:id "save"
                                   :name "intent"
                                   :value "save"}}}
           (submit-translator native-event context)))))

(deftest get-default-translators-includes-click-translator-with-minimal-target-and-matched-identity
  (let [document (-> (JSDOM. (str "<section id=\"action\" pavlov-on-click=\":task/save\">"
                                   "  <button id=\"save\" type=\"button\">Save</button>"
                                   "</section>"))
                     (.-window)
                     (.-document))
        button (.querySelector document "#save")
        action (.querySelector document "#action")
        native-event (.createEvent document "Event")
         context {:dom/event-name "click"
                  :pavlov-on-click ":task/save"
                  :pavlov-entity-id "task-42"
                  :matched-el action}
        translator (get dom/built-in-default-translators "click")]
    (.initEvent native-event "click" true true)
    (.dispatchEvent button native-event)
    (is (= {:type :dom/click
            :dom/event-name "click"
             :pavlov-on-click :task/save
            :pavlov-entity-id "task-42"
            :dom/target {:id "save"
                         :tag "button"
                         :type "button"}
            :dom/matched {:id "action"
                          :tag "section"}}
           (translator native-event context)))))

(deftest get-default-translators-includes-focus-translators-with-pure-data-payloads
  (let [document (-> (JSDOM. (str "<section id=\"action\""
                                  " pavlov-on-focusin=\":task/focused\""
                                  " pavlov-on-focusout=\":task/blurred\">"
                                  "  <input id=\"task\" name=\"task\">"
                                  "  <input id=\"next\" name=\"next\">"
                                  "</section>"))
                     (.-window)
                     (.-document))
        action (.querySelector document "#action")
        input (.querySelector document "#task")
        next-input (.querySelector document "#next")
        native-event (.createEvent document "Event")
        translators dom/built-in-default-translators
        focusin-translator (get translators "focusin")
        focusout-translator (get translators "focusout")
         context {:dom/event-name "focusout"
                  :pavlov-on-focusout ":task/blurred"
                  :pavlov-focus-scope "task-panel"
                  :matched-el action}]
    (.initEvent native-event "focusout" true true)
    (js/Object.defineProperty native-event
                              "relatedTarget"
                              #js {:value next-input
                                   :configurable true})
    (.dispatchEvent input native-event)
    (is (fn? focusin-translator))
    (is (fn? focusout-translator))
    (is (= {:type :dom/focusout
            :dom/event-name "focusout"
             :pavlov-on-focusout :task/blurred
            :pavlov-focus-scope "task-panel"
            :dom/target {:id "task"
                         :tag "input"
                         :type "text"}
            :dom/matched {:id "action"
                          :tag "section"}
            :dom/related-target {:id "next"
                                 :tag "input"
                                 :type "text"}}
           (focusout-translator native-event context)))))

(deftest get-default-translators-includes-change-translator-for-text-input-commits
  (let [document (-> (JSDOM. "<input id=\"task\" name=\"task\" value=\"Buy milk\">")
                     (.-window)
                     (.-document))
        input (.querySelector document "#task")
        native-event (.createEvent document "Event")
         context {:dom/event-name "change"
                  :pavlov-on-change ":task-form/input-changed"
                  :pavlov-input-scope "primary"}
        translator (get dom/built-in-default-translators "change")]
    (.initEvent native-event "change" true true)
    (.dispatchEvent input native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/change
              :dom/event-name "change"
               :pavlov-on-change :task-form/input-changed
              :pavlov-input-scope "primary"
              :dom/input {:name "task"
                          :value "Buy milk"
                          :target {:id "task"
                                   :tag "input"
                                   :type "text"}}}
             (translator native-event context))))))

(deftest get-default-translators-includes-reset-translator-for-pure-data-form-values
  (let [document (-> (JSDOM. (str "<form id=\"task-form\">"
                                  "  <input name=\"task\" value=\"Buy milk\">"
                                  "  <input name=\"priority\" value=\"high\">"
                                  "  <button name=\"intent\" value=\"clear\" type=\"reset\">Reset</button>"
                                  "</form>"))
                     (.-window)
                     (.-document))
        form (.querySelector document "#task-form")
        native-event (.createEvent document "Event")
         context {:dom/event-name "reset"
                  :pavlov-on-reset ":task-form/reset"
                  :pavlov-form-id "task-form"}
        translator (get dom/built-in-default-translators "reset")]
    (.initEvent native-event "reset" true true)
    (.dispatchEvent form native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/reset
              :dom/event-name "reset"
               :pavlov-on-reset :task-form/reset
              :pavlov-form-id "task-form"
              :dom/form {:values {:task "Buy milk"
                                  :priority "high"}}}
             (translator native-event context))))))

(deftest get-default-translators-includes-keydown-translator-with-pure-data-key-metadata
  (let [dom (JSDOM. (str "<section id=\"shortcut-scope\" pavlov-on-keydown=\":task-form/shortcut\">"
                          "  <input id=\"task\" name=\"task\" type=\"text\">"
                          "</section>"))
        window (.-window dom)
        document (.-document window)
        input (.querySelector document "#task")
        scope (.querySelector document "#shortcut-scope")
        native-event (new (.-KeyboardEvent window)
                          "keydown"
                          #js {:bubbles true
                               :key "Enter"
                               :code "Enter"
                               :altKey true
                               :ctrlKey false
                               :metaKey false
                               :shiftKey true
                               :repeat true
                               :isComposing true})
         context {:dom/event-name "keydown"
                  :pavlov-on-keydown ":task-form/shortcut"
                  :pavlov-shortcut-scope "task-form"
                  :matched-el scope}
        translator (get dom/built-in-default-translators "keydown")]
    (.dispatchEvent input native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/keydown
              :dom/event-name "keydown"
               :pavlov-on-keydown :task-form/shortcut
              :pavlov-shortcut-scope "task-form"
              :dom/target {:id "task"
                           :tag "input"
                           :type "text"}
              :dom/matched {:id "shortcut-scope"
                            :tag "section"}
              :dom/key {:key "Enter"
                        :code "Enter"
                        :alt? true
                        :ctrl? false
                        :meta? false
                         :shift? true
                         :repeat? true
                         :composing? true}}
             (translator native-event context))))))

(deftest get-default-translators-includes-drag-translator-with-pure-data-drag-metadata
  (let [dom (JSDOM. (str "<section id=\"drag-scope\" pavlov-on-drag=\":grid/dragging\" pavlov-grid-id=\"telemetry\">"
                         "  <button id=\"apples\" type=\"button\" draggable=\"true\">Apples</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#apples")
        scope (.querySelector document "#drag-scope")
        native-event (new (.-MouseEvent window)
                          "drag"
                          #js {:bubbles true
                               :clientX 412
                               :clientY 18
                               :altKey false
                               :ctrlKey true
                               :metaKey false
                               :shiftKey true})
        context {:dom/event-name "drag"
                 :pavlov-on-drag ":grid/dragging"
                 :pavlov-grid-id "telemetry"
                 :matched-el scope}
        translator (get dom/built-in-default-translators "drag")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/drag
              :dom/event-name "drag"
              :pavlov-on-drag :grid/dragging
              :pavlov-grid-id "telemetry"
              :dom/target {:id "apples"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "drag-scope"
                            :tag "section"}
              :dom/drag {:client-x 412
                         :client-y 18
                         :alt? false
                         :ctrl? true
                         :meta? false
                         :shift? true
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))

(deftest get-default-translators-includes-dragstart-translator-for-drag-source-identity-and-metadata
  (let [dom (JSDOM. (str "<section id=\"drag-scope\">"
                         "  <button id=\"apples\""
                         "          type=\"button\""
                         "          draggable=\"true\""
                         "          pavlov-on-dragstart=\":grid/column-drag-started\""
                         "          pavlov-column-id=\"apples\">Apples</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#apples")
        native-event (new (.-MouseEvent window)
                          "dragstart"
                          #js {:bubbles true
                               :clientX 120
                               :clientY 24
                               :altKey false
                               :ctrlKey false
                               :metaKey false
                               :shiftKey false})
        context {:dom/event-name "dragstart"
                 :pavlov-on-dragstart ":grid/column-drag-started"
                 :pavlov-column-id "apples"
                 :matched-el button}
        translator (get dom/built-in-default-translators "dragstart")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/dragstart
              :dom/event-name "dragstart"
              :pavlov-on-dragstart :grid/column-drag-started
              :pavlov-column-id "apples"
              :dom/target {:id "apples"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "apples"
                            :tag "button"}
              :dom/drag {:client-x 120
                         :client-y 24
                         :alt? false
                         :ctrl? false
                         :meta? false
                         :shift? false
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))

(deftest get-default-translators-includes-dragover-translator-for-drop-target-metadata
  (let [dom (JSDOM. (str "<section id=\"drag-scope\""
                         "          pavlov-on-dragover=\":grid/column-drag-over\""
                         "          pavlov-column-id=\"beans\">"
                         "  <button id=\"beans\" type=\"button\">Beans</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#beans")
        scope (.querySelector document "#drag-scope")
        native-event (new (.-MouseEvent window)
                          "dragover"
                          #js {:bubbles true
                               :clientX 225
                               :clientY 31
                               :altKey true
                               :ctrlKey false
                               :metaKey false
                               :shiftKey true})
        context {:dom/event-name "dragover"
                 :pavlov-on-dragover ":grid/column-drag-over"
                 :pavlov-column-id "beans"
                 :matched-el scope}
        translator (get dom/built-in-default-translators "dragover")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/dragover
              :dom/event-name "dragover"
              :pavlov-on-dragover :grid/column-drag-over
              :pavlov-column-id "beans"
              :dom/target {:id "beans"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "drag-scope"
                            :tag "section"}
              :dom/drag {:client-x 225
                         :client-y 31
                         :alt? true
                         :ctrl? false
                         :meta? false
                         :shift? true
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))

(deftest get-default-translators-includes-dragend-translator-for-drag-completion-metadata
  (let [dom (JSDOM. (str "<section id=\"drag-scope\""
                         "          pavlov-on-dragend=\":grid/column-drag-ended\""
                         "          pavlov-column-id=\"apples\">"
                         "  <button id=\"apples\" type=\"button\" draggable=\"true\">Apples</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#apples")
        scope (.querySelector document "#drag-scope")
        native-event (new (.-MouseEvent window)
                          "dragend"
                          #js {:bubbles true
                               :clientX 310
                               :clientY 45
                               :altKey false
                               :ctrlKey false
                               :metaKey true
                               :shiftKey false})
        context {:dom/event-name "dragend"
                 :pavlov-on-dragend ":grid/column-drag-ended"
                 :pavlov-column-id "apples"
                 :matched-el scope}
        translator (get dom/built-in-default-translators "dragend")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/dragend
              :dom/event-name "dragend"
              :pavlov-on-dragend :grid/column-drag-ended
              :pavlov-column-id "apples"
              :dom/target {:id "apples"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "drag-scope"
                            :tag "section"}
              :dom/drag {:client-x 310
                         :client-y 45
                         :alt? false
                         :ctrl? false
                         :meta? true
                         :shift? false
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))

(deftest get-default-translators-includes-dragleave-translator-for-drop-zone-exit-metadata
  (let [dom (JSDOM. (str "<section id=\"drag-scope\""
                         "          pavlov-on-dragleave=\":grid/column-drag-left\""
                         "          pavlov-column-id=\"beans\">"
                         "  <button id=\"beans\" type=\"button\">Beans</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#beans")
        scope (.querySelector document "#drag-scope")
        native-event (new (.-MouseEvent window)
                          "dragleave"
                          #js {:bubbles true
                               :clientX 280
                               :clientY 39
                               :altKey false
                               :ctrlKey true
                               :metaKey false
                               :shiftKey false})
        context {:dom/event-name "dragleave"
                 :pavlov-on-dragleave ":grid/column-drag-left"
                 :pavlov-column-id "beans"
                 :matched-el scope}
        translator (get dom/built-in-default-translators "dragleave")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/dragleave
              :dom/event-name "dragleave"
              :pavlov-on-dragleave :grid/column-drag-left
              :pavlov-column-id "beans"
              :dom/target {:id "beans"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "drag-scope"
                            :tag "section"}
              :dom/drag {:client-x 280
                         :client-y 39
                         :alt? false
                         :ctrl? true
                         :meta? false
                         :shift? false
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))

(deftest get-default-translators-includes-drop-translator-for-drop-target-and-transfer-metadata
  (let [dom (JSDOM. (str "<section id=\"drop-scope\">"
                         "  <button id=\"beans\""
                         "          type=\"button\""
                         "          pavlov-on-drop=\":grid/column-dropped\""
                         "          pavlov-column-id=\"beans\">Beans</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#beans")
        native-event (new (.-MouseEvent window)
                          "drop"
                          #js {:bubbles true
                               :clientX 248
                               :clientY 28
                               :altKey false
                               :ctrlKey false
                               :metaKey false
                               :shiftKey true})
        context {:dom/event-name "drop"
                 :pavlov-on-drop ":grid/column-dropped"
                 :pavlov-column-id "beans"
                 :matched-el button}
        translator (get dom/built-in-default-translators "drop")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/drop
              :dom/event-name "drop"
              :pavlov-on-drop :grid/column-dropped
              :pavlov-column-id "beans"
              :dom/target {:id "beans"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "beans"
                            :tag "button"}
              :dom/drag {:client-x 248
                         :client-y 28
                         :alt? false
                         :ctrl? false
                         :meta? false
                         :shift? true
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))

(deftest get-default-translators-includes-dragenter-translator-for-drop-zone-entry-metadata
  (let [dom (JSDOM. (str "<section id=\"drag-scope\""
                         "          pavlov-on-dragenter=\":grid/column-drag-entered\""
                         "          pavlov-column-id=\"beans\">"
                         "  <button id=\"beans\" type=\"button\">Beans</button>"
                         "</section>"))
        window (.-window dom)
        document (.-document window)
        button (.querySelector document "#beans")
        scope (.querySelector document "#drag-scope")
        native-event (new (.-MouseEvent window)
                          "dragenter"
                          #js {:bubbles true
                               :clientX 230
                               :clientY 30
                               :altKey false
                               :ctrlKey false
                               :metaKey true
                               :shiftKey true})
        context {:dom/event-name "dragenter"
                 :pavlov-on-dragenter ":grid/column-drag-entered"
                 :pavlov-column-id "beans"
                 :matched-el scope}
        translator (get dom/built-in-default-translators "dragenter")]
    (define-readonly! native-event "dataTransfer" (make-drag-data-transfer))
    (.dispatchEvent button native-event)
    (is (fn? translator))
    (when (fn? translator)
      (is (= {:type :dom/dragenter
              :dom/event-name "dragenter"
              :pavlov-on-dragenter :grid/column-drag-entered
              :pavlov-column-id "beans"
              :dom/target {:id "beans"
                           :tag "button"
                           :type "button"}
              :dom/matched {:id "drag-scope"
                            :tag "section"}
              :dom/drag {:client-x 230
                         :client-y 30
                         :alt? false
                         :ctrl? false
                         :meta? true
                         :shift? true
                         :drop-effect "move"
                         :effect-allowed "move"
                         :types ["text/plain" "application/x.pavlov-column"]
                         :items [{:kind "string"
                                  :type "text/plain"}
                                 {:kind "string"
                                  :type "application/x.pavlov-column"}]}}
             (translator native-event context))))))
