(ns pavlov-data-grid.view
  "Event constructors and small helpers that the core and the features share.
  Everything here is a pure function."
  (:require [clojure.string :as str]))

(defn part-changed
  "A feature's new state, for the query. `:affects` says what kind of change it
  is, so that others can react without knowing the feature. It is a set of:
  - `:rows`, which rows match, or how they are grouped
  - `:order`
  - `:page`

  It is empty when a feature only announces where it starts, takes back a view that is
  restored, or changes nothing that a query needs, such as the order of the columns.

  `params` is what a link to this view has for the part: a vector of
  `[name text]`, which is empty for the default. A name may appear more than once.
  Leave `params` out for a part that a link must not set."
  ([grid-id part value affects]
   {:type :data-grid/part-changed
    :grid/id grid-id
    :part part
    :value value
    :affects affects})
  ([grid-id part value affects params]
   (assoc (part-changed grid-id part value affects)
          :params params)))

(defn affects?
  "True if `event` is a part changing in a way that is one of `kinds`."
  [event kinds]
  (and (= :data-grid/part-changed (:type event))
       (boolean (some kinds (:affects event)))))

(defn param-values
  "The texts that a `:data-grid/view-restored` event has for a name. They come
  from a link, so they can be anything."
  [event param-name]
  (into []
        (keep (fn [[k text]] (when (= param-name k) text)))
        (:params event)))

(defn column-name
  "The database's name for a column of the config."
  [{:keys [id column]}]
  (or column id))

(defn expression
  "What to compare or to group by for a column, in HoneySQL. A type that the grid does
  not know, such as an enum, goes by its text. `:as-text` is that of the dialect."
  [{:keys [type] :as column} {:keys [as-text]}]
  (cond-> (column-name column)
    (= :other type) as-text))

(defn html-id?
  "True if a keyword can be a part of HTML, of CSS selectors and of links as it
  is."
  [id]
  (and (simple-keyword? id)
       (some? (re-matches #"[A-Za-z][A-Za-z0-9_-]*" (name id)))))

(defn find-column
  [{:keys [columns]} column-id]
  (first (filter #(= column-id (:id %)) columns)))

(defn add-condition
  "Add a HoneySQL condition to a query. Without one, return the query as it is."
  [query condition]
  (cond-> query
    condition (update :where #(if % [:and % condition] condition))))

(defn having-values
  "Leave only the rows that have some values. `path` is a vector of `[column-id value]`,
  and the config that a feature's SQL function gets has the dialect."
  [query path {:keys [dialect] :as config}]
  (reduce (fn [query [column-id value]]
            (let [expression (expression (find-column config column-id) dialect)]
              (add-condition query (if (nil? value)
                                     [:is expression nil]
                                     [:= expression value]))))
          query
          path))

(defn send-ops
  "Ask the browser to apply DOM ops."
  [ops]
  {:type :pavlov.web.server/send-event
   :event {:type :pavlov.web.dom/ops
           :ops (vec ops)}})

(defn selector
  "Match a class within one grid."
  [grid-id class]
  (str "[data-grid-id=\"" (name grid-id) "\"] ." class))

(defn column-class
  "Match a class within one column, for use as the class in the functions below."
  [class column-id]
  (str class "[data-column=\"" (name column-id) "\"]"))

(defn address-text
  "The address of a group as an attribute, `data-group`. An address is the number of the
  page's query, and then a position for each level of groups."
  [address]
  (str/join "." address))

(defn group-class
  "Match a class that belongs to one group, for use as the class in the functions
  below."
  [class address]
  (str class "[data-group=\"" (address-text address) "\"]"))

(defn set-property
  [grid-id class property value]
  {:selector (selector grid-id class)
   :kind :set
   :member property
   :value value})

(defn set-attribute
  [grid-id class attribute value]
  {:selector (selector grid-id class)
   :kind :call
   :member "setAttribute"
   :args [attribute (str value)]})

(defn message
  "The value of an element's `pavlov-send` attribute: the event it sends to the
  server. If the element is an input, the browser adds what is in it, as
  `:value`. For a click with the Shift key, it adds `:shift?`."
  [event]
  (pr-str event))

(def message-type
  "The browser event that asks for an element's `pavlov-send` to be sent. An
  element names it in `pavlov-on-click`, `pavlov-on-change` and so on."
  ":data-grid.client/message")

(defn drag-attributes
  "Let users drag an element, which stands for a column, to where `drop-attributes` are."
  [{:keys [id label]}]
  {:pavlov-drag (name id)
   :pavlov-drag-label label})

(defn accepts
  "The value of the attribute `pavlov-accepts`: the columns that can be dropped."
  [column-ids]
  (str/join " " (map name column-ids)))

(defn drop-attributes
  "Let users drop columns on an element. It then sends `event` with the `:column`, and the
  one that it was dropped `:before`, or nil if it is the last. The others are the elements
  within it that can be dragged. The element accepts nothing until its `pavlov-accepts`
  says so."
  [event]
  {:pavlov-accepts ""
   :pavlov-send (message event)})

(defn- track
  "A column's width: the one that the user gave it, or a share of the room. The browser's
  control for a date and time needs more room than others."
  [{:keys [id type]}]
  (str "var(--dg-width-" (name id) ", minmax(var("
       (if (= :timestamp type) "--dg-timestamp-min-width" "--dg-column-min-width")
       "), 1fr))"))

(defn columns-style
  "A style sheet that shows some of a grid's columns, in the order of `visible-ids`. Every
  row has the cells of all columns, in the order of the config, so that this is all that
  changes when a column moves.

  A row for a group begins with its label, which has all the room up to the first
  aggregates. Those of the first column are beside the label.

  `:lead-widths` of the config are those of the cells that features put before the columns."
  [grid-id {:keys [columns lead-widths]} visible-ids]
  (let [lead (count lead-widths)
        grid (str "[data-grid-id=\"" (name grid-id) "\"] ")
        rule (fn [selector declarations] (str grid selector " { " declarations " }\n"))
        cell (fn [i] (str ".data-grid__row:not(.data-grid__group-row) > :nth-child(" (+ lead i 1) ")"))
        in-column (fn [id] (str " > [data-column=\"" (name id) "\"]"))
        places (zipmap visible-ids (rest (range)))
        placed (fn [place] (if place (str "grid-column: " (+ lead place)) "display: none"))
        by-id (into {} (map (juxt :id identity)) columns)
        visible (map by-id visible-ids)
        label-span (inc (count (take-while (comp nil? :aggregates) (rest visible))))]
    (str "@layer data-grid.structure {\n"
         (rule ".data-grid__table" (str "--dg-columns: " (str/join " " (concat lead-widths (map track visible)))
                    (when (pos? lead)
                      (str "; --dg-lead: calc(" (str/join " + " lead-widths) ")"))))
         (str/join (for [i (range 1 (inc lead))]
                     (rule (str ".data-grid__row > .data-grid__lead:nth-child(" i ")")
                           (str "grid-column: " i))))
         (rule ".data-grid__group-label" (str "grid-column: " (inc lead) " / span " label-span))
         (str/join
          (map-indexed
           (fn [i {:keys [id aggregates]}]
             (let [place (places id)
                   first? (= 1 place)]
               (str (rule (cell i)
                          (cond-> (placed place)
                            first? (str "; --dg-indent: calc(var(--dg-level, 0) * 1.25rem)")))
                    (when aggregates
                      (str (rule (str ".data-grid__group-row" (in-column id))
                                 (placed (when-not first? place)))
                           (when first?
                             (rule (str ".data-grid__group-label" (in-column id))
                                   "display: contents")))))))
           columns))
         "}")))

(defn button-ops
  "Make a button send `event`, or nothing if it is nil. It is then not `disabled`, because
  that would take the focus away from someone who presses it with the keyboard."
  [grid-id class event]
  (if event
    [(set-attribute grid-id class "aria-disabled" false)
     (set-attribute grid-id class "pavlov-on-click" message-type)
     (set-attribute grid-id class "pavlov-send" (message event))]
    [(set-attribute grid-id class "aria-disabled" true)
     {:selector (selector grid-id class)
      :kind :call
      :member "removeAttribute"
      :args ["pavlov-on-click"]}]))

(defn grouped-digits
  "1234567 as \"1,234,567\"."
  [n]
  (str/replace (str n) #"\B(?=(\d{3})+$)" ","))
