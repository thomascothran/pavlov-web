(ns pavlov-web-data-grid.schema
  "Malli schemas for the data that the browser and the server exchange. This is the
  only namespace that requires Malli.

  The query's schema is built from a description of the grids, so a query can only
  name columns that exist, and only use them in ways they allow. See
  `pavlov-web-data-grid.grids` for the description, and the example queries in
  `test` for what each part of a query means."
  (:require [malli.core :as m]
            [malli.transform :as mt])
  (:import [java.time LocalDate]
           [java.time.format DateTimeParseException]))

(defn- iso-date?
  [s]
  (and (string? s)
       (try (LocalDate/parse s)
            true
            (catch DateTimeParseException _ false))))

(def ^:private types
  "What each type of column allows in a filter and in an aggregate."
  {:text   {:value      :string
            :operators  [:= :not=]
            :aggregates []}
   :date   {:value      [:fn {:error/message "should be a date, such as 2027-01-31"}
                         iso-date?]
            :operators  [:= :not= :< :<= :> :>=]
            :aggregates [:min :max]}
   :number {:value      [:or :int :double]
            :operators  [:= :not= :< :<= :> :>=]
            :aggregates [:min :max :sum :avg]}})

(defn- columns-that-can
  [ability columns]
  (filter (comp ability :can) columns))

(defn- one-of
  "A schema for the name of any of these columns."
  [columns]
  (into [:enum] (map :name) columns))

(defn- vector-from
  "A schema for a vector in which no two items have the same `(key-fn item)`. If no
  column can be in it, `columns` is empty and so must the vector be."
  [columns item-schema key-fn]
  (if (empty? columns)
    [:vector {:max 0} :any]
    [:and
     [:vector (item-schema columns)]
     [:fn {:error/message "should not use a column twice"}
      (fn [items]
        (or (empty? items)
            (apply distinct? (map key-fn items))))]]))

(defn- column-filter
  "For example, `[:any-of [:= \"open\"] [:= \"blocked\"]]`."
  [{:keys [type]}]
  (let [{:keys [operators value]} (types type)]
    [:cat
     [:enum :any-of :all-of]
     [:+ [:tuple (into [:enum] operators) value]]]))

(defn- filters
  "For example, `{:status [:any-of [:= \"open\"]]}`."
  [columns]
  (into [:map {:closed true}]
        (for [column (columns-that-can :filter columns)]
          [(:name column) {:optional true} (column-filter column)])))

(defn- grouping
  "For example, `{:column :project}`."
  [columns]
  [:map {:closed true}
   [:column (one-of columns)]])

(defn- sorting
  "For example, `{:column :due :direction :asc}`."
  [columns]
  [:map {:closed true}
   [:column (one-of columns)]
   [:direction [:enum :asc :desc]]])

(defn- aggregate
  "For example, `{:op :max :column :due}`."
  [columns]
  (into [:multi {:dispatch (comp keyword :column)}]
        (for [{:keys [name type]} columns]
          [name [:map {:closed true}
                 [:op (into [:enum] (:aggregates (types type)))]
                 [:column [:enum name]]]])))

(def ^:private collapsed-group
  "For example, `[\"Website redesign\" \"open\"]`. A value is nil in the group of rows
  that have no value, such as tasks with no due date."
  [:vector {:min 1} [:maybe [:or :string :int :double]]])

(defn- grid-query
  "A schema for the queries of one grid."
  [grid-name {:keys [columns]}]
  (let [always-visible (remove (comp :hide :can) columns)]
    [:and
     [:map {:closed true}
      [:query/name [:enum grid-name]]
      [:query/columns (vector-from columns one-of identity)]
      [:query/search :string]
      [:query/filters (filters columns)]
      [:query/group-by (vector-from (columns-that-can :group columns) grouping :column)]
      [:query/aggregates (vector-from (columns-that-can :aggregate columns) aggregate identity)]
      [:query/collapsed [:vector collapsed-group]]
      [:query/sort (vector-from (columns-that-can :sort columns) sorting :column)]
      [:query/page [:int {:min 1}]]
      [:query/page-size [:int {:min 1 :max 100}]]]

     [:fn {:error/message "should show every column that cannot be hidden"
           :error/path    [:query/columns]}
      (fn [query]
        (every? (set (:query/columns query)) (map :name always-visible)))]

     [:fn {:error/message "should not have more values than there are groupings"
           :error/path    [:query/collapsed]}
      (fn [{:query/keys [collapsed group-by]}]
        (every? #(<= (count %) (count group-by)) collapsed))]]))

(defn query-schema
  "A schema for a query of any of these `grids`."
  [grids]
  (into [:multi {:dispatch (comp keyword :query/name)}]
        (for [[grid-name grid] grids]
          [grid-name (grid-query grid-name grid)])))

(defn make-query-conformer
  "Return a function that takes a query from a browser. It returns the query, with
  keywords in place of the strings that Squint sends, or nil if the query is not
  valid for these `grids`.

  Nothing is removed to make a query valid. If an unknown filter were dropped, the
  user would see more rows than they asked for."
  [grids]
  (let [schema (query-schema grids)
        decode (m/decoder schema mt/json-transformer)
        valid? (m/validator schema)]
    (fn [message]
      (let [query (decode message)]
        (when (valid? query)
          query)))))
