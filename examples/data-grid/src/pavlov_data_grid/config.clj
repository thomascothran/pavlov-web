(ns pavlov-data-grid.config
  "Check a grid's config, and fill in its defaults."
  (:require [clojure.string :as str]
            [malli.core :as m]
            [malli.error :as me]
            [malli.transform :as mt]
            [pavlov-data-grid.cells :as cells]
            [pavlov-data-grid.view :as view]))

(def ^:private source-schema
  [:or
   [:map {:closed true}
    [:table [:or :keyword [:vector {:min 1} :keyword]]]]
   [:map {:closed true}
    [:sql [:cat :string [:* :any]]]]])

(def ^:private column-entries
  [[:id [:and simple-keyword?
         [:fn {:error/message "should have only letters, digits, - and _"} view/html-id?]]]
   [:label :string]
   [:column {:optional true} :keyword]
   [:class {:optional true} :string]
   [:format {:optional true} [:string {:min 1}]]])

(def ^:private grid-entries
  [[:label :string]
   [:source source-schema]
   [:class {:optional true} :string]
   [:row-key {:optional true} [:vector {:min 1} :keyword]]
   [:page-size {:optional true :default 50} [:int {:min 1}]]
   [:timeout-seconds {:optional true :default 10} [:int {:min 1}]]])

(defn- schema
  "Features add the entries that they need, so a key that no feature knows is an
  error."
  [features]
  (let [column (into [:map {:closed true}]
                     (concat column-entries (mapcat (comp :column :config) features)))]
    (into [:map {:closed true}
           [:columns
            [:and
             [:vector {:min 1} column]
             [:fn {:error/message "should have a different :id for each column"}
              (fn [columns] (or (empty? columns) (apply distinct? (map :id columns))))]]]]
          (concat grid-entries (mapcat (comp :grid :config) features)))))

(defn- add-column-types
  [{:keys [label row-key columns] :as config} types]
  (let [type-of (fn [column-name]
                  (or (get types (name column-name))
                      (throw (ex-info
                              (str "The source of the grid " (pr-str label)
                                   " has no column " (pr-str (name column-name))
                                   ". It has "
                                   (str/join ", " (map pr-str (sort (keys types))))
                                   ".")
                              {:column column-name}))))]
    (run! type-of row-key)
    (assoc config :columns
           (mapv #(assoc % :type (type-of (view/column-name %))) columns))))

(defn prepare
  "Return `config` with its defaults, and with a `:type` for each column. Throw if
  something in it or in `:cells` is wrong, so that a mistake is found when the app
  starts.

  `find-types` takes the config and returns a map of column name to type. A
  feature's `:check` takes the config with the types, and returns what is wrong
  with it, or nil."
  [config {:keys [features cells]} find-types]
  (let [schema (schema features)
        config (m/decode schema config
                         (mt/default-value-transformer
                          {::mt/add-optional-keys true}))]
    (when-let [problem (m/explain schema config)]
      (let [errors (me/humanize problem)]
        (throw (ex-info (str "The config of the grid " (pr-str (:label config))
                             " is not valid: " (pr-str errors))
                        {:errors errors}))))
    (let [types (find-types config)
          config (add-column-types config types)]
      (when-let [problem (or (cells/problem config cells types)
                             (some #(% config) (keep :check features)))]
        (throw (ex-info (str "The config of the grid " (pr-str (:label config))
                             " is not valid: " problem)
                        {:problem problem})))
      config)))
