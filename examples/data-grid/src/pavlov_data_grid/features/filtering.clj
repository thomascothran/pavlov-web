(ns pavlov-data-grid.features.filtering
  "Filters for each column that allows them, in a row below the headings.

  Two bthreads: `filters` decides which rows match, and `filter-controls` shows
  what is wrong with what was typed. Both follow what is in the controls, which for
  each column is:

  ```clojure
  {:match :any                      ; or :all
   :conditions {1 {:operator :between
                   :texts [\"10\" \"20\"]}     ; or the texts chosen from a list
                3 {:operator :> :texts [\"100\" \"\"]}}}
  ```

  The first condition is always open. The user opens and closes the others, and
  each keeps its number, so closing one moves none of the others.

  A filter is what a condition means, such as `[:between 10 20]`. That of a column
  with several is `[:any [:between 10 20] [:> 100]]`. The values have the type of the
  column, because PostgreSQL does not compare a number with a text."
  (:require [clojure.string :as str]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b])
  (:import (java.time DateTimeException LocalDate LocalDateTime)))

;; What the config allows

(def ^:private operators
  "In the order in which to offer them. `:name` is for links and the browser. The
  browser shows only the sign when the list is closed."
  [{:operator :contains :name "contains" :sign "⊃" :label "contains"}
   {:operator :not-contains :name "not-contains" :sign "⊅" :label "does not contain"}
   {:operator := :name "eq" :sign "=" :label "equals"}
   {:operator :not= :name "neq" :sign "≠" :label "is not"}
   {:operator :> :name "gt" :sign ">" :label "above"}
   {:operator :>= :name "gte" :sign "≥" :label "at least"}
   {:operator :< :name "lt" :sign "<" :label "below"}
   {:operator :<= :name "lte" :sign "≤" :label "at most"}
   {:operator :between :name "between" :sign "↔" :label "between"}
   {:operator :in :name "in" :sign "∈" :label "is one of"}
   {:operator :not-in :name "not-in" :sign "∉" :label "is none of"}
   {:operator :empty :name "empty" :sign "○" :label "is empty"}
   {:operator :not-empty :name "not-empty" :sign "●" :label "is not empty"}])

(def ^:private operator-names
  (into {} (map (juxt :operator :name)) operators))

(def ^:private operator-labels
  (into {} (map (juxt :operator :label)) operators))

(def ^:private operators-of-type
  "A type that the grid does not know is compared as text."
  (update-vals
   {:integer #{:= :not= :> :>= :< :<= :between :in :not-in}
    :decimal #{:= :not= :> :>= :< :<= :between :in :not-in}
    :text #{:contains :not-contains := :not= :in :not-in}
    :boolean #{:= :not=}
    :date #{:= :not= :> :>= :< :<= :between}
    ;; The browser's control has no seconds, so `:=` would find next to nothing.
    :timestamp #{:> :>= :< :<= :between}
    :other #{:contains :not-contains := :not= :in :not-in}}
   #(conj % :empty :not-empty)))

(def ^:private config-entries
  {:column [[:filter {:optional true}
             [:set {:min 1} (into [:enum] (map :operator) operators)]]
            [:options {:optional true} [:vector {:min 1} [:or [:string {:min 1}] number?]]]
            [:max-conditions {:optional true} [:int {:min 1}]]]})

(defn- filter-columns
  [{:keys [columns]}]
  (filter :filter columns))

(defn- allowed-operators
  [{:keys [filter]}]
  (into [] (comp (map :operator) (keep filter)) operators))

(defn- needs-text?
  [operator]
  (not (contains? #{nil :empty :not-empty} operator)))

(defn- several?
  "True if a column's filter is a list to choose several from."
  [{:keys [filter]}]
  (boolean (some filter [:in :not-in])))

(defn- places
  "The numbers that a column's conditions can have."
  [{:keys [max-conditions]}]
  (range 1 (inc (or max-conditions 1))))

(declare parse-text)

(defn- check-column
  "Return what is wrong with a column's config, or nil."
  [{:keys [id type filter options] :as column}]
  (let [wrong (remove (operators-of-type type) filter)]
    (cond
      (nil? filter)
      (when-let [k (some #(when (% column) %) [:options :max-conditions])]
        (str id " has " k " but no :filter"))

      (seq wrong)
      (str id " is of the type " type ", which cannot have the filter " (first wrong))

      (and (several? column) (not options))
      (str id " has the filter " (some filter [:in :not-in]) ", which needs :options")

      (and options
           (not (some #(and (some % filter) (every? (conj % :empty :not-empty) filter))
                      [#{:in :not-in} #{:= :not=}])))
      (str id " has :options, so its :filter needs :in or :not-in, to choose several, or "
           ":= or :not=, to choose one. Only :empty and :not-empty can be beside them")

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

(defn- texts-used
  "The texts that count for a condition's operator. The others stay in the controls,
  in case the user goes back to an operator that has them."
  [{:keys [operator texts]}]
  (cond
    (not (needs-text? operator)) []
    (contains? #{:between :in :not-in} operator) texts
    :else (take 1 texts)))

(defn- parse-condition
  "Return `{:filter filter}`, `{:error message}`, or an empty map if nothing is
  entered."
  [{:keys [type options] :as column} {:keys [operator] :as condition}]
  (let [texts (texts-used condition)]
    (cond
      (nil? operator) {}
      (not (needs-text? operator)) {:filter [operator]}
      (every? str/blank? texts) {}
      options (parse-options column operator texts)
      (= :between operator) (parse-range type texts)
      :else (let [{:keys [value error]} (parse-text type (first texts))]
              (if error
                {:error error}
                {:filter [operator value]})))))

;; What is in the controls

(defn- empty-condition
  "It must not filter anything, so an operator that needs no text is not the first
  one. If a column has no others, its condition starts without an operator."
  [column]
  {:operator (first (filter needs-text? (allowed-operators column)))
   :texts (if (several? column) [] ["" ""])})

(defn- empty-input
  [column]
  {:match :all
   :conditions {1 (empty-condition column)}})

(defn- toggle
  "Choose an option, or no longer choose it. Keep the order of the config."
  [{:keys [options]} texts text]
  (let [chosen (set texts)
        chosen (if (chosen text) (disj chosen text) (conj chosen text))]
    (filterv chosen (map str options))))

(defn- change-condition
  [column condition {:keys [field value]}]
  (case field
    :operator (let [allowed (allowed-operators column)]
                (if-let [operator (some #(when (= value (operator-names %)) %) allowed)]
                  (assoc condition :operator operator)
                  (cond-> condition
                    (and (= "" value) (not-any? needs-text? allowed))
                    (assoc :operator nil))))
    (:from :to) (cond-> condition
                  (not (several? column))
                  (assoc-in [:texts (if (= :from field) 0 1)] value))
    :option (cond-> condition
              (several? column)
              (update :texts #(toggle column % value)))))

(defn- change-input
  "A column's input after a `filter-changed` event. An event for a condition that is
  not open is too late, or not from the page."
  [column input {:keys [condition field value] :or {condition 1}}]
  (cond
    (= :match field)
    (if-let [match (get {"all" :all "any" :any} value)]
      (assoc input :match match)
      input)

    (get-in input [:conditions condition])
    (update-in input [:conditions condition] #(change-condition column % {:field field
                                                                          :value value}))

    :else input))

(defn- add-condition
  "Open the first condition that is not open, if there is one."
  [column input]
  (if-let [place (first (remove (:conditions input) (places column)))]
    (assoc-in input [:conditions place] (empty-condition column))
    input))

(defn- remove-condition
  [input place]
  (cond-> input
    (not= 1 place) (update :conditions dissoc place)))

(defn- param-name
  "The first condition has no number, so the links of a column with one stay the same
  when its config allows more."
  [{:keys [id]} place suffix]
  (str "filter." (name id) "." (when (< 1 place) (str place ".")) suffix))

(defn- restored-condition
  "A condition in a restored view, or nil if the link has none that is allowed."
  [column event place]
  (first (for [operator (allowed-operators column)
               :let [texts (view/param-values
                            event (param-name column place (operator-names operator)))
                     condition (cond-> (assoc (empty-condition column) :operator operator)
                                 (needs-text? operator)
                                 (assoc :texts (if (several? column)
                                                 (vec (distinct texts))
                                                 (subvec (into texts ["" ""]) 0 2))))]
               :when (and (seq texts)
                          (every? #(<= (count %) max-text-length) texts)
                          (:filter (parse-condition column condition)))]
           condition)))

(defn- restored-input
  "A column's input in a restored view. What is not allowed is left out."
  [column event]
  (let [match (first (view/param-values event (param-name column 1 "match")))]
    (cond-> (update (empty-input column) :conditions
                    into (for [place (places column)
                               :let [condition (restored-condition column event place)]
                               :when condition]
                           [place condition]))
      (= "any" match) (assoc :match :any))))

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

    :data-grid/filter-added
    (let [id (:column event)]
      (update inputs id #(add-condition (view/find-column config id) %)))

    :data-grid/filter-removed
    (update inputs (:column event) remove-condition (:condition event))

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
                :data-grid/filter-added {:grid/id grid-id}
                :data-grid/filter-removed {:grid/id grid-id}
                :data-grid/filters-cleared {:grid/id grid-id}
                :data-grid/view-restored {:grid/id grid-id}}})

;; The bthreads

(defn- keep-usable
  "`usable` has each condition as it was when it last had no error. The rows follow
  that, so a mistake while typing leaves them as they are."
  [config usable inputs]
  (into {}
        (for [{:keys [id] :as column} (filter-columns config)
              :let [{:keys [conditions] :as input} (get inputs id)]]
          [id (assoc input :conditions
                     (into {}
                           (for [[place condition] conditions]
                             [place (if (:error (parse-condition column condition))
                                      (get-in usable [id :conditions place]
                                              (empty-condition column))
                                      condition)])))])))

(defn- entered
  "The conditions of a column that filter something, as `[place condition filter]` and
  in order."
  [column {:keys [conditions]}]
  (for [place (places column)
        :let [condition (get conditions place)
              {:keys [filter]} (when condition (parse-condition column condition))]
        :when filter]
    [place condition filter]))

(defn- filters
  "A map of column ID to filter, for the columns that have one."
  [config usable]
  (into {}
        (for [{:keys [id] :as column} (filter-columns config)
              :let [{:keys [match] :as input} (get usable id)
                    [filter & more :as filters] (map peek (entered column input))]
              :when filter]
          [id (if more (into [match] filters) filter)])))

(defn- params
  [config usable]
  (vec (for [{:keys [id] :as column} (filter-columns config)
             :let [{:keys [match] :as input} (get usable id)
                   entered (entered column input)]
             param (concat
                    (for [[place {:keys [operator] :as condition}] entered
                          text (if (needs-text? operator) (texts-used condition) [""])]
                      [(param-name column place (operator-names operator)) text])
                    (when (and (next entered) (= :any match))
                      [[(param-name column 1 "match") "any"]]))]
         param)))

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

(defn- in-condition
  "Match a class within one condition of a column, or the condition itself."
  ([column-id place]
   (in-column column-id (str "data-grid__filter-condition[data-condition=\"" place "\"]")))
  ([column-id place class]
   (str (in-condition column-id place) " ." class)))

(defn- state-ops
  "Show whether a condition filters, and what is wrong with it. Leave alone what the
  user types in, because they may have typed more by now."
  [grid-id {:keys [id type options] :as column} place {:keys [operator texts] :as condition}]
  (let [{:keys [filter error]} (parse-condition column condition)
        set-property (fn [class property value]
                       (view/set-property grid-id (in-condition id place class) property value))]
    (concat
     [(view/set-attribute grid-id (in-condition id place) "data-active" (boolean filter))
      (set-property "data-grid__filter-error" "textContent" (or error ""))
      (set-property "data-grid__filter-inputs" "hidden" (not (needs-text? operator)))]
     (if (several? column)
       [(set-property "data-grid__filter-chosen" "textContent"
                      (case (count texts)
                        0 "Any"
                        1 (first texts)
                        (str (count texts) " chosen")))]
       [(view/set-attribute grid-id (in-condition id place "data-grid__filter-from")
                            "aria-invalid" (boolean error))])
     (when-not (or options (= :boolean type) (not (needs-text? operator)))
       [(set-property "data-grid__filter-from" "placeholder" (placeholder operator))
        (set-property "data-grid__filter-to" "hidden" (not= :between operator))]))))

(defn- text-ops
  "Put a condition in its controls."
  [grid-id {:keys [id options] :as column} place {:keys [operator texts]}]
  (let [set-property (fn [class property value]
                       (view/set-property grid-id (in-condition id place class) property value))]
    (cons (set-property "data-grid__filter-operator" "value" (operator-names operator ""))
          (if (several? column)
            (let [chosen (set texts)]
              (for [option (map str options)]
                (set-property (str "data-grid__filter-option[value=" (pr-str option) "]")
                              "checked" (contains? chosen option))))
            [(set-property "data-grid__filter-from" "value" (first texts))
             (set-property "data-grid__filter-to" "value" (second texts))]))))

(defn- column-ops
  "Show which conditions of a column are open."
  [grid-id {:keys [id] :as column} {:keys [match conditions]} replace?]
  (when (next (places column))
    (concat
     (for [place (rest (places column))]
       (view/set-property grid-id (in-condition id place) "hidden"
                          (not (contains? conditions place))))
     [(view/set-property grid-id (in-column id "data-grid__filter-match") "hidden"
                         (nil? (next conditions)))
      (view/set-attribute grid-id (in-column id "data-grid__add-filter") "aria-disabled"
                          (= (count conditions) (count (places column))))]
     (when replace?
       (for [value [:all :any]]
         (view/set-property grid-id
                            (in-column id (str "data-grid__filter-match-choice[value=\""
                                               (name value) "\"]"))
                            "checked" (= value match)))))))

(defn- focus-ops
  "The user goes on in the condition that they opened. After one is closed, the button
  that they pressed is gone, and the one to open another is the closest to it."
  [grid-id config inputs [column-id place]]
  (let [column (view/find-column config column-id)
        class (cond
                (not (get-in inputs [column-id :conditions place]))
                (in-column column-id "data-grid__add-filter")

                (next (allowed-operators column))
                (in-condition column-id place "data-grid__filter-operator")

                (several? column)
                (in-condition column-id place "data-grid__filter-chosen")

                :else
                (in-condition column-id place "data-grid__filter-from"))]
    [{:selector (view/selector grid-id class) :kind :call :member "focus" :args []}]))

(defn- control-ops
  "Bring the controls from what they showed, or nil, to `inputs`."
  [grid-id config {:keys [shown inputs replace-texts? toggled]}]
  (concat
   (for [{:keys [id] :as column} (filter-columns config)
         :let [input (get inputs id)]
         :when (or replace-texts? (not= input (get shown id)))
         op (concat
             (column-ops grid-id column input replace-texts?)
             (for [[place condition] (sort-by key (:conditions input))
                   ;; It may still have what was in it before it was closed.
                   :let [replace? (or replace-texts? (some #{[id place]} toggled))]
                   op (concat
                       (when replace?
                         (text-ops grid-id column place condition))
                       (when (or replace?
                                 (not= condition (get-in shown [id :conditions place])))
                         (state-ops grid-id column place condition)))]
               op))]
     op)
   [(view/set-property grid-id "data-grid__clear-filters" "hidden"
                       (not-any? (fn [{:keys [operator texts]}]
                                   (or (contains? #{:empty :not-empty} operator)
                                       (not-every? str/blank? texts)))
                                 (mapcat (comp vals :conditions) (vals inputs))))]
   (when-let [place (last toggled)]
     (focus-ops grid-id config inputs place))))

(defn- newly-toggled
  "The conditions, as `[column-id place]`, that `event` opened or closed for the user."
  [before after {:keys [type column]}]
  (when (contains? #{:data-grid/filter-added :data-grid/filter-removed} type)
    (let [places (fn [inputs] (set (keys (get-in inputs [column :conditions]))))
          before (places before)
          after (places after)]
      (for [place (concat (remove after before) (remove before after))]
        [column place]))))

(defn- make-controls-bthread
  [grid-id config]
  (b/step
   (fn [state event]
     (let [state (or state {:connected? false :replace-texts? true :toggled []})
           before (:inputs state)
           inputs (next-inputs config before event)
           {:keys [shown connected? replace-texts?] :as state}
           (cond-> (-> state
                       (assoc :inputs inputs)
                       (update :toggled into (newly-toggled before inputs event)))
             (= :pavlov.web.server/connected (:type event))
             (assoc :connected? true)

             (contains? #{:data-grid/filters-cleared :data-grid/view-restored}
                        (:type event))
             (assoc :replace-texts? true :toggled [])

             ;; Our own request, so the browser has the inputs as they are now.
             (= :pavlov.web.server/send-event (:type event))
             (assoc :shown inputs :replace-texts? false :toggled []))]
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
      ;; The first, if it is left out.
      [:condition {:optional true} pos-int?]
      [:field [:enum :operator :from :to :option :match]]
      [:value [:string {:max max-text-length}]]]
     :data-grid/filter-added [[:column (into [:enum] ids)]]
     :data-grid/filter-removed [[:column (into [:enum] ids)]
                                [:condition pos-int?]]
     :data-grid/filters-cleared []}))

;; The markup

(defn- changed
  "The `pavlov-send` of a control."
  [grid-id {:keys [id]} place field]
  (view/message {:type :data-grid/filter-changed
                 :grid/id grid-id
                 :column id
                 :condition place
                 :field field}))

(defn- control-label
  "What a screen reader calls a control."
  [text place]
  (cond-> text
    (< 1 place) (str ", condition " place)))

(defn- operator-list
  [grid-id {:keys [label] :as column} place]
  (let [allowed (allowed-operators column)]
    [:select {:class "data-grid__filter-operator"
              :aria-label (control-label (str "How to filter " label) place)
              :autocomplete "off"
              :disabled (= 1 (count allowed))
              :pavlov-on-change view/message-type
              :pavlov-send (changed grid-id column place :operator)}
     (when (not-any? needs-text? allowed)
       [:option {:value ""} "Any"])
     (for [{:keys [operator name sign label]} operators
           :when (some #{operator} allowed)]
       [:option {:value name} sign " " label])]))

(defn- choice
  "A list to choose one from, as `[value text]`."
  [grid-id {:keys [label] :as column} place choices]
  [:select {:class "data-grid__filter-from"
            :pavlov-enter ""
            :aria-label (control-label (str "Filter " label) place)
            :autocomplete "off"
            :pavlov-on-change view/message-type
            :pavlov-send (changed grid-id column place :from)}
   [:option {:value ""} "Any"]
   (for [[value text] choices]
     [:option {:value value} text])])

(defn- several-choices
  "A list to choose several from. It is a popover, because the grid would cut off
  anything else that does not fit in it."
  [grid-id {:keys [id label options] :as column} place]
  (let [popover-id (str "data-grid-" (name grid-id) "-" (name id) "-options-" place)
        anchor (str "--" popover-id)]
    (list
     [:button {:class "data-grid__filter-chosen"
               :pavlov-enter ""
               :type "button"
               :aria-label (control-label (str "Filter " label) place)
               :popovertarget popover-id
               :style (str "anchor-name: " anchor)}
      "Any"]
     [:div {:class "data-grid__menu data-grid__options data-grid__filter-options"
            :id popover-id
            :popover "auto"
            :role "group"
            :aria-label (control-label label place)
            :style (str "position-anchor: " anchor)}
      (for [option (map str options)]
        [:label
         [:input {:class "data-grid__option data-grid__filter-option"
                  :type "checkbox"
                  :value option
                  :autocomplete "off"
                  :pavlov-on-change view/message-type
                  :pavlov-send (changed grid-id column place :option)}]
         " " option])])))

(defn- text-input
  [grid-id {:keys [label type] :as column} place field]
  [:input (merge {:class ["data-grid__filter-input" (str "data-grid__filter-" (name field))]
                  :type "text"
                  :pavlov-enter (when (= :from field) "")
                  :aria-label (control-label
                               (str "Filter " label (when (= :to field) ", up to")) place)
                  :hidden (= :to field)
                  :placeholder (if (= :to field)
                                 "to"
                                 (placeholder (:operator (empty-condition column))))
                  :maxlength max-text-length
                  :autocomplete "off"
                  :spellcheck "false"
                  ;; Wait for a pause in typing, but not after Enter.
                  :pavlov-on-input view/message-type
                  :pavlov-input-debounce-ms 250
                  :pavlov-on-change view/message-type
                  :pavlov-send (changed grid-id column place field)}
                 (case type
                   (:integer :decimal) {:inputmode "decimal"}
                   :date {:type "date"}
                   :timestamp {:type "datetime-local"}
                   nil))])

(defn- add-button
  [grid-id {:keys [id label]}]
  [:button {:class "data-grid__filter-button data-grid__add-filter"
            :type "button"
            :aria-label (str "Add a condition for " label)
            :title "Add a condition"
            :pavlov-on-click view/message-type
            :pavlov-send (view/message {:type :data-grid/filter-added
                                        :grid/id grid-id
                                        :column id})}
   "+"])

(defn- remove-button
  [grid-id {:keys [id label]} place]
  [:button {:class "data-grid__filter-button data-grid__remove-filter"
            :type "button"
            :aria-label (str "Remove condition " place " for " label)
            :title "Remove this condition"
            :pavlov-on-click view/message-type
            :pavlov-send (view/message {:type :data-grid/filter-removed
                                        :grid/id grid-id
                                        :column id
                                        :condition place})}
   "×"])

(defn- condition-controls
  [grid-id {:keys [type options] :as column} place]
  (let [choices (cond
                  (several? column) nil
                  options (map (juxt str str) options)
                  (= :boolean type) [["true" "Yes"] ["false" "No"]])
        allowed (allowed-operators column)
        texts? (some needs-text? allowed)
        list? (or choices (several? column))]
    [:div {:class "data-grid__filter-condition"
           :data-condition place
           :hidden (< 1 place)}
     ;; A list says enough by itself if there is only one thing to do with it.
     (when-not (and list? (= 1 (count allowed)))
       (operator-list grid-id column place))
     [:div {:class "data-grid__filter-inputs" :hidden (not texts?)}
      (when texts?
        (cond
          (several? column) (several-choices grid-id column place)
          choices (choice grid-id column place choices)
          :else (list (text-input grid-id column place :from)
                      (text-input grid-id column place :to))))]
     (cond
       (< 1 place) (remove-button grid-id column place)
       (next (places column)) (add-button grid-id column))
     [:p {:class "data-grid__filter-error" :role "alert"}]]))

(defn- match-switch
  "Whether a row must match all conditions of a column, or any."
  [grid-id {:keys [id label] :as column}]
  [:div {:class "data-grid__filter-match"
         :role "radiogroup"
         :aria-label (str "Which conditions for " label " a row must match")
         :hidden true}
   (for [value ["all" "any"]]
     [:label
      [:input {:class "data-grid__filter-match-choice"
               :type "radio"
               :name (str "data-grid-" (name grid-id) "-" (name id) "-match")
               :value value
               :checked (= "all" value)
               :autocomplete "off"
               :pavlov-on-change view/message-type
               :pavlov-send (view/message {:type :data-grid/filter-changed
                                           :grid/id grid-id
                                           :column id
                                           :field :match})}]
      value])])

(defn- header-cell
  "It has all conditions from the start, so that opening one replaces nothing that the
  user is typing in."
  [grid-id {:keys [id filter] :as column}]
  (when filter
    [:div {:class "data-grid__filter" :data-column (name id)}
     (condition-controls grid-id column 1)
     (when-let [more (next (places column))]
       (list (match-switch grid-id column)
             (for [place more]
               (condition-controls grid-id column place))))]))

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

(defn- or-empty
  "SQL leaves out a row without a value, whatever it is compared with. A user who hides
  one value does not expect that."
  [condition expression]
  [:or condition [:is expression nil]])

(defn- condition
  [column [operator & values] {:keys [contains] :as dialect}]
  (let [[value to] values
        expression (view/expression column dialect)]
    (case operator
      :all (into [:and] (map #(condition column % dialect)) values)
      :any (into [:or] (map #(condition column % dialect)) values)
      :empty [:is expression nil]
      :not-empty [:is-not expression nil]
      :contains (contains expression value)
      :not-contains (or-empty [:not (contains expression value)] expression)
      :not= (or-empty [:<> expression value] expression)
      :in [:in expression values]
      :not-in (or-empty [:not-in expression values] expression)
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
