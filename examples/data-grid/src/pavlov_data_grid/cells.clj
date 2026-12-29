(ns pavlov-data-grid.cells
  "What is in a cell: the text of its value, or what the host app draws."
  (:require [clojure.string :as str]
            [dev.onionpancakes.chassis.core :as chassis]
            [pavlov-data-grid.log :as log])
  (:import (java.math RoundingMode)
           (java.text DecimalFormat DecimalFormatSymbols)
           (java.time LocalDate LocalDateTime)
           (java.time.format DateTimeFormatter)
           (java.time.temporal TemporalAccessor)
           (java.util Locale)))

(defn- plain-text
  [value]
  (cond
    ;; As the filter says it.
    (boolean? value) (if value "Yes" "No")
    ;; Java adds a fraction even to a whole second.
    (instance? java.sql.Timestamp value) (str/replace (str value) #"\.0$" "")
    :else (str value)))

(defn- ->temporal
  "Drivers differ in the classes that they use for dates and times."
  [value]
  (condp instance? value
    java.sql.Timestamp (.toLocalDateTime ^java.sql.Timestamp value)
    java.sql.Date (.toLocalDate ^java.sql.Date value)
    TemporalAccessor value
    nil))

(defn make-value->text
  "Return a function that takes a column's value, and returns its text. Use it on
  one thread only, because Java's formats keep state."
  [{:keys [type format]}]
  (cond
    (nil? format)
    plain-text

    (contains? #{:integer :decimal} type)
    (let [formatter (doto (DecimalFormat. format
                                          (DecimalFormatSymbols/getInstance Locale/ENGLISH))
                      (.setRoundingMode RoundingMode/HALF_UP))]
      (fn [value]
        (if (number? value) (.format formatter value) (plain-text value))))

    :else
    (let [formatter (DateTimeFormatter/ofPattern format Locale/ENGLISH)]
      (fn [value]
        (if-let [temporal (->temporal value)]
          (.format formatter temporal)
          (plain-text value))))))

(defn make-aggregate->text
  "Like `make-value->text`, for an aggregate of a column. An average can have many
  decimals, and a sum of fractions can end in a very small one."
  [{:keys [type format] :as column} aggregate]
  (make-value->text (cond-> column
                      (and (nil? format)
                           (contains? #{:sum :avg} aggregate)
                           (contains? #{:integer :decimal} type))
                      (assoc :format "0.##"))))

(defn make-value->group-label
  "Return a function that takes a value to group by, and returns the text of its group."
  [column]
  (let [value->text (make-value->text column)]
    (fn [value]
      (cond
        (nil? value) "No value"
        (= "" value) "Empty text"
        :else (value->text value)))))

(defn make-group-label
  "Return a function that takes a column's ID and a value, and returns the text of its
  group."
  [{:keys [columns]}]
  (let [labels (into {} (map (juxt :id make-value->group-label)) columns)]
    (fn [column-id value]
      ((labels column-id) value))))

(def ^:private sample-of-type
  {:integer 1
   :decimal 1.5M
   :date (LocalDate/of 2026 1 2)
   :timestamp (LocalDateTime/of 2026 1 2 3 4)})

(defn- format-problem
  "Return what is wrong with a column's `:format`, or nil."
  [{:keys [id type format] :as column}]
  (when format
    (let [sample (sample-of-type type)]
      (cond
        (nil? sample)
        (str id " is of the type " type ", which cannot have a :format")

        ;; Java takes a pattern without digits, and then shows the pattern.
        (and (number? sample) (not (re-find #"[0#]" format)))
        (str id " has the :format " (pr-str format) ", which has no 0 or #")

        :else
        (try
          ((make-value->text column) sample)
          nil
          (catch RuntimeException error
            (str id " has the :format " (pr-str format)
                 ", which does not suit its type, " type ": " (ex-message error))))))))

(defn- cell-problem
  "Return what is wrong with one of the `:cells`, or nil. `known?` is true for a
  column that `:needs` can name."
  [columns known? [id {:keys [render needs] :as cell}]]
  (let [unknown-keys (keys (dissoc cell :render :needs))
        unknown (remove known? needs)]
    (cond
      (not-any? #(= id (:id %)) columns)
      (str ":cells has " id ", which is not a column")

      (seq unknown-keys)
      (str "the cell " id " has the unknown key " (first unknown-keys))

      (not (ifn? render))
      (str "the cell " id " has no :render function")

      (seq unknown)
      (str "the cell " id " needs " (first unknown)
           ", which is neither a column's :id nor a column of the source"))))

(defn problem
  "Return what is wrong with the columns' formats or with `cells`, or nil.
  `types` has the columns of the source."
  [{:keys [columns]} cells types]
  (let [known? (into (set (map :id columns)) (map keyword) (keys types))]
    (or (some format-problem columns)
        (some #(cell-problem columns known? %) cells))))

(defn- draw
  "Draw it here, and not as a part of the page, because Hiccup can be lazy and
  then fail later. A cell that fails shows its text."
  [grid-id id render cell]
  (try
    (chassis/raw (chassis/html (render cell)))
    (catch Throwable error
      (log/failure (str "cell " id) grid-id error)
      (:text cell))))

(defn make-row->content
  "Return a function that takes a row, and returns what is in a column's cell, as
  Hiccup."
  [grid-id {:keys [id] :as column} {:keys [render]}]
  (let [value->text (make-value->text column)]
    (fn [row]
      (let [value (get row id)
            ;; Chassis escapes a string. It would not do so for every value.
            text (value->text value)]
        (if render
          (draw grid-id id render {:value value :text text :row row})
          text)))))
