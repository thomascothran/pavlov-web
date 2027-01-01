(ns pavlov-web-data-grid.schema
  "Malli schemas for the grid's data structures. This is the only namespace that
  requires Malli.

    data source  what a database can do
    view         what one grid offers
    query        what the user wants now
    result       what the backend found
    events       what happens, from a click to the drawn rows

  The schemas check the shape of the data, and nothing else. They do not know which
  columns, operators or aggregates exist, because the view and its data
  source say that. The examples in `test` explain what each part means."
  (:require [malli.core :as m]
            [malli.transform :as mt]))

(def ^:private sorting
  [:vector [:map
            [:column :keyword]
            [:direction [:enum :asc :desc]]]])

;; [:any-of [:= "open"] [:= "blocked"]]
;; A condition is an operator, followed by any values it needs.
(def ^:private column-filter
  [:cat
   [:enum :any-of :all-of]
   [:+ [:schema [:cat :keyword [:* :any]]]]])

(def ^:private grouping
  [:vector [:map [:column :keyword]]])

(def ^:private aggregates
  [:vector [:map
            [:op :keyword]
            [:column :keyword]]])

;; ["Website redesign" "open"]
(def ^:private group-path
  [:vector :any])

(def data-source
  [:map
   [:data-source/name :keyword]
   [:data-source/database :keyword]
   [:data-source/types
    [:map-of :keyword
     [:map
      ;; {:op :contains :label "contains" :arity 1}
      [:operators [:vector [:map
                            [:op :keyword]
                            [:label :string]
                            [:arity [:int {:min 0}]]]]]
      ;; {:op :max :label "Latest"}
      [:aggregates [:vector [:map
                             [:op :keyword]
                             [:label :string]]]]]]]])

(def view
  [:map
   [:view/name :keyword]
   [:view/data-source :keyword]
   ;; Each backend decides what goes here.
   [:view/source :any]
   [:view/columns
    [:vector [:map
              [:name :keyword]
              [:label :string]
              [:type :keyword]
              [:visible [:enum :always :default :optional]]
              [:can [:set :keyword]]]]]
   [:view/default-sort sorting]
   [:view/page-size [:map
                     [:default [:int {:min 1}]]
                     [:max [:int {:min 1}]]]]])

(def query
  [:map
   [:query/name :keyword]
   [:query/columns [:vector :keyword]]
   [:query/search :string]

   [:query/filters [:map-of :keyword column-filter]]
   [:query/group-by grouping]
   [:query/aggregates aggregates]
   [:query/collapsed [:vector group-path]]
   [:query/sort sorting]
   [:query/page [:int {:min 1}]]
   [:query/page-size [:int {:min 1}]]])

(def result
  [:map
   ;; {:title "Write copy" :due "2027-01-15"}
   [:result/rows [:vector [:map-of :keyword :any]]]
   ;; Whether there is another page after this one.
   [:result/more? :boolean]
   ;; Counting every matching row can be slow, so a backend can estimate the total,
   ;; or leave it out.
   [:result/total {:optional true} [:int {:min 0}]]
   [:result/estimated-total {:optional true} [:int {:min 0}]]
   ;; The total will follow, in its own event.
   [:result/total-pending? {:optional true} :boolean]
   ;; [["Website redesign" "open"] ["2027-02-10" 20]]
   ;; The path to a group, and its values.
   [:result/aggregates [:vector [:tuple group-path [:vector :any]]]]])

(defn- grid-event
  "Every event says which grid it is for, because a page can have several."
  [event-type & fields]
  (into [:map
         [:type [:= event-type]]
         [:grid/id :string]]
        fields))

(defn- request-event
  "An event about one request. The ID tells the browser which request it is for."
  [event-type & fields]
  (apply grid-event event-type [:request-id :int] fields))

(def events
  "A map from each event's type to its schema."
  (into {}
        (map (fn [[event-type make-schema & fields]]
               [event-type (apply make-schema event-type fields)]))
        [;; The user changes the query.
         [:grid/sort-toggled        grid-event    [:column :keyword]]
         [:grid/filter-set          grid-event    [:column :keyword] [:filter column-filter]]
         [:grid/filter-cleared      grid-event    [:column :keyword]]
         [:grid/all-filters-cleared grid-event]
         [:grid/search-changed      grid-event    [:text :string]]
         [:grid/column-shown        grid-event    [:column :keyword]]
         [:grid/column-hidden       grid-event    [:column :keyword]]
         [:grid/column-moved        grid-event    [:column :keyword] [:position [:int {:min 0}]]]
         [:grid/grouping-set        grid-event    [:group-by grouping]]
         [:grid/aggregates-set      grid-event    [:aggregates aggregates]]
         [:grid/group-toggled       grid-event    [:path group-path]]
         [:grid/page-selected       grid-event    [:page [:int {:min 1}]]]
         [:grid/page-size-selected  grid-event    [:page-size [:int {:min 1}]]]

         ;; The browser sends the query.
         [:grid/send                grid-event]
         [:grid/query-submitted     request-event [:query query]]

         ;; The server rejects it, or asks the backend to run it.
         [:grid/query-rejected      request-event [:problems [:sequential [:map [:problem :keyword]]]]]
         [:grid/run-query!          request-event [:view view] [:query query]]

         ;; A newer request has replaced this one.
         [:grid/cancel-query!       request-event]

         ;; The backend answers.
         [:grid/query-succeeded     request-event [:result result]]
         [:grid/query-failed        request-event [:reason :keyword]]
         [:grid/total-counted       request-event [:total [:int {:min 0}]]]
         [:grid/total-failed        request-event [:reason :keyword]]

         ;; The server sends HTML. Pavlov Web defines the DOM ops.
         [:grid/drawn               request-event [:ops [:vector :map]]]]))

(defn make-conformer
  "Return a function that takes data from a browser. It returns the data, with
  keywords in place of the strings that Squint sends, or nil if the data does not
  match `schema`."
  [schema]
  (let [decode (m/decoder schema mt/json-transformer)
        valid? (m/validator schema)]
    (fn [message]
      (let [data (decode message)]
        (when (valid? data)
          data)))))

(defn make-validator
  "Return a function that says whether data matches `schema`. Nothing is converted.
  Use this for data that does not come from a browser."
  [schema]
  (m/validator schema))
