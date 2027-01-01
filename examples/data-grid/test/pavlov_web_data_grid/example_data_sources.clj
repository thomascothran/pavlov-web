(ns pavlov-web-data-grid.example-data-sources
  "Example data sources, for use in tests and as documentation.

  A data source describes a database: what can be done with each type of column.
  Every view of the same database shares it.

  Connection details and passwords are not here. They go to the code that runs the
  queries.")

(def postgres
  {;; Views refer to the data source by this name.
   :data-source/name     :tasks-db
   ;; Which backend translates and runs the queries.
   :data-source/database :postgres
   ;; The types a column can have in a view.
   :data-source/types
   {:text
    {;; What a filter can do, in the order the user sees the choices.
     ;;
     ;;   :op     what queries call it
     ;;   :label  what the user sees
     ;;   :arity  how many values it takes, so how many inputs the filter draws
     :operators  [{:op :contains :label "contains" :arity 1}
                  {:op := :label "is" :arity 1}
                  {:op :not= :label "is not" :arity 1}
                  {:op :blank :label "is blank" :arity 0}]
     ;; What can be calculated from a column. Text has none.
     :aggregates []}

    ;; The same operator can have a different label for each type.
    :date
    {:operators  [{:op := :label "is on" :arity 1}
                  {:op :not= :label "is not on" :arity 1}
                  {:op :< :label "is before" :arity 1}
                  {:op :>= :label "is on or after" :arity 1}
                  {:op :between :label "is between" :arity 2}
                  {:op :blank :label "is blank" :arity 0}]
     :aggregates [{:op :min :label "Earliest"}
                  {:op :max :label "Latest"}]}

    :number
    {:operators  [{:op := :label "equals" :arity 1}
                  {:op :not= :label "does not equal" :arity 1}
                  {:op :< :label "is less than" :arity 1}
                  {:op :>= :label "is at least" :arity 1}
                  {:op :between :label "is between" :arity 2}
                  {:op :blank :label "is blank" :arity 0}]
     :aggregates [{:op :sum :label "Total"}
                  {:op :avg :label "Average"}
                  {:op :min :label "Lowest"}
                  {:op :max :label "Highest"}]}}})

;; Elasticsearch has two types for text. It splits `:text` into words, to search it.
;; It keeps `:keyword` whole, so that can be compared.
(def elasticsearch
  {:data-source/name     :task-search
   :data-source/database :elasticsearch
   :data-source/types
   {:text
    {:operators  [{:op :matches :label "has the words" :arity 1}]
     :aggregates []}

    :keyword
    {:operators  [{:op := :label "is" :arity 1}
                  {:op :not= :label "is not" :arity 1}
                  {:op :blank :label "is blank" :arity 0}]
     :aggregates []}

    :date
    {:operators  [{:op :< :label "is before" :arity 1}
                  {:op :>= :label "is on or after" :arity 1}]
     :aggregates [{:op :max :label "Latest"}]}}})

;; Every example, by name.
(def all
  {:tasks-db    postgres
   :task-search elasticsearch})
