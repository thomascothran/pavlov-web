(ns pavlov-data-grid.network-model-test
  "Try every order in which clicks, messages, answers and failures of the network can come,
  with the browser's program and the server's together."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.db :as db]
            [pavlov-data-grid.grid :as grid]
            [pavlov-data-grid.two-programs :as two-programs]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.model.check :as check]))

(defn- make-grid
  [config]
  (with-redefs [db/source-columns (constantly {"id" :integer "name" :text
                                               "kind" :text "size" :integer})]
    (grid/make-grid (merge {:label "Things"
                            :source {:table :things}
                            :row-key [:id]
                            :columns [{:id :id :label "ID" :sort? true}
                                      {:id :name :label "Name" :filter #{:contains}}
                                      {:id :kind :label "Kind" :group? true}
                                      {:id :size :label "Size" :aggregates [:sum]}]
                            :selection {}
                            :page-sizes [50 100]}
                           config)
                    {})))

(defn- answer
  "Answer a query with rows that say what was asked, so that a page with rows of another
  query is not the same."
  [{:keys [purpose parts row-keys]}]
  (let [group-by (first (get-in parts [:grouping :columns]))
        {:keys [number size]} (:page parts)
        none? (some #{:none} (vals (:conditions parts)))
        asked (pr-str (into (sorted-map) (dissoc parts :columns)))
        row (fn [id] {:id id :name asked :kind "a" :size id [:row-key :id] id})]
    (case purpose
      :count {:type :data-grid/count-loaded
              :group-by group-by
              :total (cond none? 0 group-by 2 :else 120)}
      :copy {:type :data-grid/rows-loaded
             :columns [:id :name]
             :rows (map (comp row :id) row-keys)}
      (:rows :group) {:type :data-grid/rows-loaded
                      :group-by group-by
                      :rows (cond
                              none? []
                              group-by (for [value ["a" "b"]]
                                         {:value value :count 2 [:size :sum] 7})
                              :else [(row (inc (* size (dec number))))])
                      :more? (and (not group-by) (= 1 number))})))

(defn- make-one-grid [config]
  (let [page (grid/make-page {:grids {:g (make-grid config)}})]
    {:page page :html (chassis/html (grid/shell page :g))}))

(def ^:private one-grid
  (delay (make-one-grid {})))

(def ^:private one-grid-without-total
  (delay (make-one-grid {:count :none})))

;; What a page must be when all is done

(def ^:private settled [:browser :pavlov-data-grid.two-programs/settled])

(def ^:private fresh-page
  "What a new visit to an address shows, over a network without trouble."
  (memoize
   (fn [{:keys [page html]} fragment]
     (let [{:keys [bthreads environment-bthreads]}
           (two-programs/make-bthreads {:page page :html html :answer answer
                                        :fragment fragment})
           !settled (promise)
           program (bp/make-program!
                    (merge bthreads environment-bthreads)
                    {:subscribers {:settled (fn [event _program]
                                              (when (= settled (:type event))
                                                (deliver !settled event)))}})]
       (try
         (or (deref !settled 10000 nil)
             (throw (ex-info "The page never settled" {:fragment fragment})))
         (finally (bp/stop! program)))))))

(defn- matches? [html selector]
  (boolean (seq (two-programs/select html selector))))

(defn- failed?
  [html]
  (or (matches? html "[data-state=failed]")
      (str/includes? html "Total unknown")
      (str/includes? html "Could not load")))

(def ^:private differences
  "Where a page is not as a new one at the same address. Many paths end with the same page."
  (memoize
   (fn [app html fragment]
     (into []
           (comp (remove (partial apply =)) (take 5))
           (map vector
                (two-programs/looks html)
                (two-programs/looks (:html (fresh-page app fragment))))))))

(defn- problem
  "What is wrong with a page on which nothing more will happen, or nil."
  [app {:keys [html fragment connected? unlinked? lost did]}]
  (cond
    (not connected?) :not-connected
    (matches? html "[inert]:not([data-state=failed] *)") :switched-off
    (matches? html "[data-state=loading]:not([inert] *), [aria-busy=true]") :loading

    ;; Without a click since the connection was lost.
    (and lost
         (= did (:did lost))
         (not= fragment (:fragment lost)))
    [:lost-view (:fragment lost) fragment]

    (and (not unlinked?) (not (failed? html)) (seq (differences app html fragment)))
    [:not-as-new fragment (differences app html fragment)]))

(def ^:private copy-or-settled
  #{settled
    [:browser :data-grid.client/copy-started]
    [:browser :data-grid.client/copied]})

(defn- make-settled-bthread
  "End with a violation if the page is not as it must be, or if a copy never ended."
  [problem]
  (b/step
   (fn [copying? {:keys [type] :as event}]
     (case (when (vector? type) (second type))
       :data-grid.client/copy-started [true {:wait-on copy-or-settled}]
       :data-grid.client/copied [false {:wait-on copy-or-settled}]
       :pavlov-data-grid.two-programs/settled
       (let [problem (or (when copying? :still-copying) (problem event))]
         [copying?
          {:request
           #{(if problem
               {:type ::wrong-page :problem problem :invariant-violated true
                :terminal true}
               {:type ::done :last (peek (:did event)) :terminal true})}}])
       [copying? {:wait-on copy-or-settled}]))))

(defn- check
  ([app options] (check app options (partial problem app)))
  ([app options problem]
   (check/check
    (merge (two-programs/make-bthreads (merge app {:answer answer} options))
           {:safety-bthreads {:settled (make-settled-bthread problem)}
            ;; The user got to do each of the actions.
            :possible-where (for [action (keys (:actions options))]
                              [::done {:last action}])
            :max-nodes 300000}))))

(defn- on
  "A click on a class, or a new `value` of the input that has it."
  ([class] {:on (view/selector :g class)})
  ([class value] (assoc (on class) :value value)))

(defn- in-column [class column-id]
  (view/column-class class column-id))

(def ^:private actions
  {:next-page (on "data-grid__next-page")
   :page-number (on "data-grid__page-number" "3")
   :link {:link "g.page=2"}
   :sort (on "data-grid__sort")
   :filter (on "data-grid__filter-from" "x")
   :clear-filters (on "data-grid__clear-filters")
   :hide-column (on (in-column "data-grid__hide-column" :kind))
   :group (on (in-column "data-grid__group-choice" :kind))
   :open-group (assoc (on "data-grid__group-toggle") :unlinked? true)
   :select-row (assoc (on "data-grid__select-row") :unlinked? true)
   :copy (assoc (on "data-grid__copy") :unlinked? true)
   :retry (on "data-grid__retry")})

;; Two grids that the page's own code links

(defn- make-link-bthread
  "Limit `:details` to what is selected in `:g`."
  []
  (b/step
   (fn [_state {:keys [type row-keys]}]
     [nil (cond-> {:wait-where {:data-grid/selection-changed {:grid/id :g}}}
            (not= :data-grid/condition-set type)
            (assoc :request #{{:type :data-grid/condition-set
                               :grid/id :details
                               :id :link
                               :value (if (seq row-keys)
                                        [:in :id (mapv :id row-keys)]
                                        :none)}}))])))

(def ^:private linked-grids
  (delay
    (let [plain {:columns [{:id :id :label "ID"} {:id :name :label "Name"}] :count :none}
          page (grid/make-page {:grids {:g (make-grid plain)
                                        :details (make-grid plain)}
                                :bthreads (fn [_request] {:link (make-link-bthread)})})]
      {:page page
       :html (chassis/html [(grid/shell page :g) (grid/shell page :details)])})))

(defn- link-problem
  "The details must be those of what is selected on the page."
  [app {:keys [html] :as page}]
  (or (problem app page)
      (let [selected? (matches? html "[data-grid-id=g] [aria-selected=true]")
            details (two-programs/text html "[data-grid-id=details] .data-grid__body")]
        (when (not= selected? (str/includes? details "[:in :id [1]]"))
          [:not-linked selected? details]))))

