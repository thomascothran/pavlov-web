(ns pavlov-data-grid.features.filtering
  "A filter for each column that allows one, in a row below the headings.

  Two bthreads: `filters` decides which rows match, and `filter-controls` shows
  what is wrong with what was typed. Both follow what is in the controls, which is
  an *input* for each column:

  ```clojure
  {:operator :between
   :texts [\"10\" \"20\"]}     ; or the texts chosen from a list
  ```

  A filter is what an input means, such as `[:between 10 20]`. Its values have the
  type of the column, because PostgreSQL does not compare a number with a text."
  (:require [clojure.string :as str]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b])
  (:import (java.time DateTimeException LocalDate LocalDateTime)))

;; What the config allows

(def ^:private operators
  "In the order in which to offer them. `:name` is for links and the browser. The
  browser shows only the sign when the list is closed."
  [{:operator :contains :name "contains" :sign "⊃" :label "contains"}
   {:operator := :name "eq" :sign "=" :label "equals"}
   {:operator :> :name "gt" :sign ">" :label "above"}
   {:operator :>= :name "gte" :sign "≥" :label "at least"}
   {:operator :< :name "lt" :sign "<" :label "below"}
   {:operator :<= :name "lte" :sign "≤" :label "at most"}
   {:operator :between :name "between" :sign "↔" :label "between"}
   {:operator :in :name "in"}])

(def ^:private operator-names
  (into {} (map (juxt :operator :name)) operators))

(def ^:private operator-labels
  (into {} (map (juxt :operator :label)) operators))

(def ^:private operators-of-type
  "A type that the grid does not know is compared as text."
  {:integer #{:= :> :>= :< :<= :between :in}
   :decimal #{:= :> :>= :< :<= :between :in}
   :text #{:contains := :in}
   :boolean #{:=}
   :date #{:= :> :>= :< :<= :between}
   ;; The browser's control has no seconds, so `:=` would find next to nothing.
   :timestamp #{:> :>= :< :<= :between}
   :other #{:contains := :in}})

(def ^:private config-entries
  {:column [[:filter {:optional true}
             [:set {:min 1} (into [:enum] (map :operator) operators)]]
            [:options {:optional true} [:vector {:min 1} [:or [:string {:min 1}] number?]]]]})

(defn- filter-columns
  [{:keys [columns]}]
  (filter :filter columns))

(defn- allowed-operators
  [{:keys [filter]}]
  (into [] (comp (map :operator) (keep filter)) operators))

(declare parse-text)

(defn- check-column
  "Return what is wrong with a column's config, or nil."
  [{:keys [id type filter options]}]
  (let [wrong (remove (operators-of-type type) filter)]
    (cond
      (and (nil? filter) (nil? options))
      nil

      (nil? filter)
      (str id " has :options but no :filter")

      (seq wrong)
      (str id " is of the type " type ", which cannot have the filter " (first wrong))

      (and (:in filter) (not options))
      (str id " has the filter :in, which needs :options")

      (and options (not (contains? #{#{:in} #{:=}} filter)))
      (str id " has :options, so its :filter can only be #{:in} or #{:=}")

      (some #(:error (parse-text type (str %))) options)
      (str id " has :options that are not of its type, " type))))

(defn- check
  [{:keys [columns]}]
  (some check-column columns))

;; From texts to filters

(def ^:private max-text-length 200)

(defn- parse-date-with
  [parse text message]
  (try
    {:value (parse text)}
    (catch DateTimeException _
      {:error message})))

(defn- parse-text
  "Return `{:value value}` or `{:error message}`."
  [type text]
  (case type
    :integer (if-let [number (when (re-matches #"\s*[+-]?[0-9]+\s*" text)
                               (parse-long (str/trim text)))]
               {:value number}
               {:error "Enter a whole number"})
    ;; Both databases can hold a number of 18 digits before the point, and as many
    ;; after it.
    :decimal (if (re-matches #"\s*[+-]?([0-9]{1,18}(\.[0-9]{0,18})?|\.[0-9]{1,18})\s*"
                             text)
               {:value (bigdec (str/trim text))}
               {:error "Enter a number"})
    :boolean (case text
               "true" {:value true}
               "false" {:value false}
               {:error "Choose yes or no"})
    :date (parse-date-with #(LocalDate/parse %) text "Enter a date")
    :timestamp (parse-date-with #(LocalDateTime/parse %) text "Enter a date and time")
    {:value text}))

(defn- first-error
  [parsed]
  (some #(when (:error %) %) parsed))

(defn- parse-range
  [type [from to]]
  (let [[from to :as limits] (for [text [from to]]
                               (when-not (str/blank? text)
                                 (parse-text type text)))]
    (or (first-error limits)
        (if (and from to (pos? (compare (:value from) (:value to))))
          {:error "The first is above the second"}
          {:filter [:between (:value from) (:value to)]}))))

(defn- parse-options
  "Look the texts up in the config's options."
  [{:keys [type options]} operator texts]
  (let [texts (set texts)
        chosen (filter (comp texts str) options)]
    (if (= (count texts) (count (set (map str chosen))))
      {:filter (into [operator] (map #(:value (parse-text type (str %)))) chosen)}
      {:error "Choose from the list"})))

(defn- parse-input
  "Return `{:filter filter}`, `{:error message}`, or an empty map if nothing is
  entered."
  [{:keys [type options] :as column} {:keys [operator texts]}]
  (let [[text] texts
        ;; A second text stays when the operator changes, but only a range uses it.
        texts (if (or (= :between operator) (= :in operator)) texts (take 1 texts))]
    (cond
      (every? str/blank? texts) {}
      options (parse-options column operator texts)
      (= :between operator) (parse-range type texts)
      :else (let [{:keys [value error]} (parse-text type text)]
              (if error
                {:error error}
                {:filter [operator value]})))))

;; What is in the controls

(defn- empty-input
  [{:keys [filter] :as column}]
  {:operator (first (allowed-operators column))
   :texts (if (:in filter) [] ["" ""])})

(defn- toggle
  "Choose an option, or no longer choose it. Keep the order of the config."
  [{:keys [options]} texts text]
  (let [chosen (set texts)
        chosen (if (chosen text) (disj chosen text) (conj chosen text))]
    (filterv chosen (map str options))))

(defn- change-input
  "The input after a `filter-changed` event."
  [column input {:keys [field value]}]
  (case field
    :operator (if-let [operator (some #(when (= value (operator-names %)) %)
                                      (allowed-operators column))]
                (assoc input :operator operator)
                input)
    :from (if (= :in (:operator input)) input (assoc-in input [:texts 0] value))
    :to (if (= :in (:operator input)) input (assoc-in input [:texts 1] value))
    :option (if (= :in (:operator input))
              (update input :texts #(toggle column % value))
              input)))

(defn- param-name
  [{:keys [id]} operator]
  (str "filter." (name id) "." (operator-names operator)))

(defn- restored-input
  "A column's input in a restored view. Leave it empty if the link has something
  that is not allowed."
  [column event]
  (or (first (for [operator (allowed-operators column)
                   :let [texts (view/param-values event (param-name column operator))
                         texts (if (= :in operator)
                                 (vec (distinct texts))
                                 (subvec (into texts ["" ""]) 0 2))
                         input {:operator operator :texts texts}]
                   :when (and (every? #(<= (count %) max-text-length) texts)
                              (:filter (parse-input column input)))]
               input))
      (empty-input column)))

(defn- empty-inputs
  [config]
  (into {} (map (juxt :id empty-input)) (filter-columns config)))

(defn- next-inputs
  "What is in the controls after an event."
  [config inputs event]
  (case (:type event)
    :data-grid/filter-changed
    (let [id (:column event)]
      (update inputs id #(change-input (view/find-column config id) % event)))

    :data-grid/filters-cleared
    (empty-inputs config)

    :data-grid/view-restored
    (into {}
          (map (juxt :id #(restored-input % event)))
          (filter-columns config))

    (or inputs (empty-inputs config))))

(defn- waiting
  "Bid for the events that change what is in the controls."
  [grid-id]
  {:wait-where {:data-grid/filter-changed {:grid/id grid-id}
                :data-grid/filters-cleared {:grid/id grid-id}
                :data-grid/view-restored {:grid/id grid-id}}})

;; The bthreads

(defn- keep-usable
  "`usable` has the last input of each column that had no error. The rows follow
  that, so a mistake while typing leaves them as they are."
  [config usable inputs]
  (into {}
        (for [{:keys [id] :as column} (filter-columns config)
              :let [input (get inputs id)]]
          [id (if (:error (parse-input column input))
                (get usable id (empty-input column))
                input)])))

(defn- filters
  "A map of column ID to filter, for the columns that have one."
  [config usable]
  (into {}
        (for [{:keys [id] :as column} (filter-columns config)
              :let [{:keys [filter]} (parse-input column (get usable id))]
              :when filter]
          [id filter])))

(defn- params
  [config usable]
  (vec (for [{:keys [id] :as column} (filter-columns config)
             :let [{:keys [operator texts] :as input} (get usable id)]
             :when (:filter (parse-input column input))
             text (if (contains? #{:between :in} operator) texts (take 1 texts))]
         [(param-name column operator) text])))

(defn- make-filters-bthread
  [grid-id config]
  (b/step
   (fn [{:keys [inputs usable announced]} event]
     (let [inputs (next-inputs config inputs event)
           usable (keep-usable config usable inputs)
           announced (case (:type event)
                       :data-grid/view-restored nil
                       ;; Our own announcement.
                       :data-grid/part-changed (:value event)
                       announced)
           filters (filters config usable)]
       [{:inputs inputs :usable usable :announced announced}
        (cond-> (waiting grid-id)
          (not= filters announced)
          (assoc :request #{(view/part-changed grid-id :filters filters
                                               (if announced #{:rows} #{})
                                               (params config usable))}))]))))

(defn- placeholder
  [operator]
  (if (= :between operator) "from" (operator-labels operator)))

(defn- in-column
  "Match a class within the filter of one column."
  [column-id class]
  (str (view/column-class "data-grid__filter" column-id) " ." class))

(defn- state-ops
  "Show whether a column is filtered, and what is wrong with its input. Leave
  alone what the user types in, because they may have typed more by now."
  [grid-id {:keys [id options] :as column} {:keys [operator texts] :as input}]
  (let [{:keys [filter error]} (parse-input column input)
        set-property (fn [class property value]
                       (view/set-property grid-id (in-column id class) property value))]
    (concat
     [(view/set-attribute grid-id (view/column-class "data-grid__filter" id)
                          "data-active" (boolean filter))
      (set-property "data-grid__filter-error" "textContent" (or error ""))
      (view/set-attribute grid-id (in-column id "data-grid__filter-from")
                          "aria-invalid" (boolean error))]
     (cond
       (= :in operator)
       [(set-property "data-grid__filter-chosen" "textContent"
                      (case (count texts)
                        0 "Any"
                        1 (first texts)
                        (str (count texts) " chosen")))]

       (not options)
       [(set-property "data-grid__filter-from" "placeholder" (placeholder operator))
        (set-property "data-grid__filter-to" "hidden" (not= :between operator))]))))

(defn- text-ops
  "Put an input in a column's controls."
  [grid-id {:keys [id options]} {:keys [operator texts]}]
  (let [set-property (fn [class property value]
                       (view/set-property grid-id (in-column id class) property value))]
    (if (= :in operator)
      (let [chosen (set texts)]
        (for [option (map str options)]
          (set-property (str "data-grid__filter-option[value=" (pr-str option) "]")
                        "checked" (contains? chosen option))))
      [(set-property "data-grid__filter-operator" "value" (operator-names operator))
       (set-property "data-grid__filter-from" "value" (first texts))
       (set-property "data-grid__filter-to" "value" (second texts))])))

(defn- control-ops
  "Bring the controls from what they showed, or nil, to `inputs`."
  [grid-id config {:keys [shown inputs replace-texts?]}]
  (concat
   (for [{:keys [id] :as column} (filter-columns config)
         :let [input (get inputs id)]
         op (concat (when replace-texts?
                      (text-ops grid-id column input))
                    (when (or replace-texts? (not= input (get shown id)))
                      (state-ops grid-id column input)))]
     op)
   [(view/set-property grid-id "data-grid__clear-filters" "hidden"
                       (every? str/blank? (mapcat :texts (vals inputs))))]))

(defn- make-controls-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [{:keys [shown inputs connected? replace-texts?] :as state}
           (cond-> (-> (or state {:connected? false :replace-texts? true})
                       (update :inputs #(next-inputs config % event)))
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (contains? #{:data-grid/filters-cleared :data-grid/view-restored}
                        (:type event))
             (assoc :replace-texts? true)

             ;; Our own request, so the browser has the inputs as they are now.
             (= :pavlov.web.server/send-event (:type event))
             (as-> state (assoc state :shown (:inputs state) :replace-texts? false)))]
       [state
        (cond-> (assoc (waiting grid-id) :wait-on #{:pavlov.web.server/connected})
          (and connected? (or replace-texts? (not= inputs shown)))
          (assoc :request #{(view/send-ops (control-ops grid-id config state))}))]))))

(defn- make-bthreads
  [grid-id config]
  (when (seq (filter-columns config))
    {:filters (make-filters-bthread grid-id config)
     :filter-controls (make-controls-bthread grid-id config)}))

(defn- client-events
  [config]
  (when-let [ids (seq (map :id (filter-columns config)))]
    {:data-grid/filter-changed
     [[:column (into [:enum] ids)]
      [:field [:enum :operator :from :to :option]]
      [:value [:string {:max max-text-length}]]]
     :data-grid/filters-cleared []}))

;; The markup

(defn- changed
  "The `pavlov-send` of a control."
  [grid-id {:keys [id]} field]
  (view/message {:type :data-grid/filter-changed
                 :grid/id grid-id
                 :column id
                 :field field}))

(defn- choice
  "A list to choose one from, as `[value text]`."
  [grid-id {:keys [label] :as column} choices]
  [:select {:class "data-grid__filter-from"
            :aria-label (str "Filter " label)
            :autocomplete "off"
            :pavlov-on-change view/message-type
            :pavlov-send (changed grid-id column :from)}
   [:option {:value ""} "Any"]
   (for [[value text] choices]
     [:option {:value value} text])])

(defn- several-choices
  "A list to choose several from. It is a popover, because the grid would cut off
  anything else that does not fit in it."
  [grid-id {:keys [id label options] :as column}]
  (let [popover-id (str "data-grid-" (name grid-id) "-" (name id) "-options")
        anchor (str "--" popover-id)]
    [:div {:class "data-grid__filter-inputs"}
     [:button {:class "data-grid__filter-chosen"
               :type "button"
               :aria-label (str "Filter " label)
               :popovertarget popover-id
               :style (str "anchor-name: " anchor)}
      "Any"]
     [:div {:class "data-grid__filter-options"
            :id popover-id
            :popover "auto"
            :role "group"
            :aria-label label
            :style (str "position-anchor: " anchor)}
      (for [option (map str options)]
        [:label
         [:input {:class "data-grid__filter-option"
                  :type "checkbox"
                  :value option
                  :autocomplete "off"
                  :pavlov-on-change view/message-type
                  :pavlov-send (changed grid-id column :option)}]
         " " option])]]))

(defn- text-input
  [grid-id {:keys [label type] :as column} field]
  [:input (merge {:class ["data-grid__filter-input" (str "data-grid__filter-" (name field))]
                  :type "text"
                  :aria-label (str "Filter " label (when (= :to field) ", up to"))
                  :hidden (= :to field)
                  :placeholder (if (= :to field)
                                 "to"
                                 (placeholder (first (allowed-operators column))))
                  :maxlength max-text-length
                  :autocomplete "off"
                  :spellcheck "false"
                  ;; Wait for a pause in typing, but not after Enter.
                  :pavlov-on-input view/message-type
                  :pavlov-input-debounce-ms 250
                  :pavlov-on-change view/message-type
                  :pavlov-send (changed grid-id column field)}
                 (case type
                   (:integer :decimal) {:inputmode "decimal"}
                   :date {:type "date"}
                   :timestamp {:type "datetime-local"}
                   nil))])

(defn- text-inputs
  [grid-id {:keys [label] :as column}]
  (let [allowed (allowed-operators column)]
    (list
     [:select {:class "data-grid__filter-operator"
               :aria-label (str "How to filter " label)
               :autocomplete "off"
               :disabled (= 1 (count allowed))
               :pavlov-on-change view/message-type
               :pavlov-send (changed grid-id column :operator)}
      (for [{:keys [operator name sign label]} operators
            :when (some #{operator} allowed)]
        [:option {:value name} sign " " label])]
     [:div {:class "data-grid__filter-inputs"}
      (text-input grid-id column :from)
      (text-input grid-id column :to)])))

(defn- header-cell
  [grid-id {:keys [id type filter options] :as column}]
  (when filter
    [:div {:class "data-grid__filter" :data-column (name id)}
     (cond
       (:in filter) (several-choices grid-id column)
       options (choice grid-id column (map (juxt str str) options))
       (= :boolean type) (choice grid-id column [["true" "Yes"] ["false" "No"]])
       :else (text-inputs grid-id column))
     [:p {:class "data-grid__filter-error" :role "alert"}]]))

(defn- clear-button
  "One is always at hand, and one is where a grid says that it has no rows."
  [grid-id config]
  (when (seq (filter-columns config))
    [:button {:class "data-grid__button data-grid__clear-filters"
              :type "button"
              :hidden true
              :pavlov-on-click view/message-type
              :pavlov-send (view/message {:type :data-grid/filters-cleared
                                          :grid/id grid-id})}
     "Clear filters"]))

;; SQL

(defn- condition
  [{:keys [type] :as column} [operator & values] {:keys [contains as-text]}]
  (let [[value to] values
        expression (cond-> (view/column-name column)
                     (= :other type) as-text)]
    (case operator
      :contains (contains expression value)
      :in [:in expression values]
      :between (cond
                 (nil? to) [:>= expression value]
                 (nil? value) [:<= expression to]
                 :else [:between expression value to])
      [operator expression value])))

(defn- add-filters
  [query filters {:keys [dialect] :as config}]
  (reduce (fn [query [id filter]]
            (view/add-condition query
                                (condition (view/find-column config id) filter dialect)))
          query
          filters))

(def feature
  {:id :filtering
   :config config-entries
   :check check
   :client-events client-events
   :bthreads make-bthreads
   :sql {:filters add-filters}
   :header-cell header-cell
   :controls clear-button
   :notice-controls clear-button})
