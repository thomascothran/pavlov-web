(ns pavlov-web-data-grid.schema
  "Malli schemas for the grid's data structures. This is the only namespace that
  requires Malli.

    data source  what a database can do
    view         what one grid offers
    query        what the user wants now
    result       what the backend found

  The schemas check the shape of the data, and nothing else. They do not know which
  columns, operators or aggregates exist, because the view and its data
  source say that. The examples in `test` explain what each part means."
  (:require [malli.core :as m]
            [malli.transform :as mt]))

(def ^:private sorting
  [:vector [:map
            [:column :keyword]
            [:direction [:enum :asc :desc]]]])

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

   ;; {:status [:any-of [:= "open"] [:= "blocked"]]}
   ;; A condition is an operator, followed by any values it needs.
   [:query/filters
    [:map-of :keyword
     [:cat
      [:enum :any-of :all-of]
      [:+ [:schema [:cat :keyword [:* :any]]]]]]]

   [:query/group-by [:vector [:map [:column :keyword]]]]
   [:query/aggregates [:vector [:map
                                [:op :keyword]
                                [:column :keyword]]]]
   [:query/collapsed [:vector [:vector :any]]]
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
   ;; [["Website redesign" "open"] ["2027-02-10" 20]]
   ;; The path to a group, and its values.
   [:result/aggregates [:vector [:tuple [:vector :any] [:vector :any]]]]])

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
