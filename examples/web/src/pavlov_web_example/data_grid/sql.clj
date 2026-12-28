(ns pavlov-web-example.data-grid.sql
  "Build a grid's SQL from its config. Names come only from the config, and
  values are always parameters."
  (:require [honey.sql :as honey]))

(defn- column-name
  [{:keys [id column]}]
  (or column id))

(defn- from
  "The source as a HoneySQL `from` item."
  [{:keys [table sql]}]
  (cond
    ;; The line break ends a comment on the last line of the source, which would
    ;; otherwise hide the closing bracket.
    sql [[:raw (str "(" (first sql) "\n)")] :src]
    (vector? table) [(into [:.] table) :src]
    :else [table :src]))

(defn page-query
  "The first page of a grid, as `[sql & params]`. Each row has the columns in
  the order of the config."
  [{:keys [source columns row-key page-size]}]
  (let [[text & params] (honey/format
                         (cond-> {:select (mapv column-name columns)
                                  :from [(from source)]
                                  :limit page-size}
                           (seq row-key) (assoc :order-by (vec row-key)))
                         {:quoted true})]
    ;; The source's parameters come first, because nothing before it in the
    ;; query has any.
    (into [text] (concat (rest (:sql source)) params))))
