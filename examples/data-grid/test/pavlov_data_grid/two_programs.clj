(ns pavlov-data-grid.two-programs
  "The browser's program and the server's in one, so that the model checker can try every
  order of what happens in both, and in the network between them.

  Both have events with the same names, such as `:pavlov.web.server/connected`. So each
  bthread is put on a side, `:browser` or `:server`, and outside of it the type of its
  events is `[side type]`. The bthreads are those of the app, and do not know.

  These stand in for what is not a bthread, or has effects:

  - the network, for the WebSocket and the bridge at each end. It delivers messages in
    order, at any time. At any time it can also fail, first for the server and later for the
    browser. What is on its way is then lost, or arrives until the browser knows
  - the database, which answers at any time, and can fail
  - the page, for the DOM and the user, who can only click what is there
  - the clipboard and the clock"
  (:require [clojure.string :as str]
            [pavlov-data-grid.client.address :as address]
            [pavlov-data-grid.client.bthreads :as client]
            [pavlov-data-grid.grid :as grid]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.bthread.proto :as proto])
  (:import (org.jsoup Jsoup)
           (org.jsoup.nodes Document Element)))

;; Sides

(defn- outer-event [side event]
  (if (map? event)
    (update event :type #(vector side %))
    {:type [side event]}))

(defn- inner-event [event]
  (some-> event (update :type second)))

(declare on-side)

(defn- ordered
  "A bid's priority with a small difference for each bthread. Those that all want something
  at once then go in one order, and not in every one, of which there are too many here. The
  models of a single program try them all. What comes from outside has no order."
  [bid turn]
  (let [priority (or (:priority bid) 0)]
    (assoc bid :priority (cond-> priority
                           (< -1000 priority 1000) (+ turn)))))

(defn- outer-bid
  "A bid with the names that it has outside of its side. Every bthread also waits for the end
  of its side."
  [side turn bid]
  (let [outer-type #(vector side %)
        outer-types #(into #{} (map outer-type) %)
        outer-keys #(update-keys % outer-type)]
    (cond-> (update (ordered bid turn) :wait-on #(conj (outer-types %) [side ::stopped]))
      (:request bid) (update :request #(into #{} (map (partial outer-event side)) %))
      (:block bid) (update :block outer-types)
      (:wait-where bid) (update :wait-where outer-keys)
      (:block-where bid) (update :block-where outer-keys)
      (:bthreads bid) (update :bthreads #(on-side side turn %)))))

(defn- on-side
  "Put `{name bthread}` on a side. `turn` is between 0 and 1, and is that of the bthread
  that starts these."
  [side turn bthreads]
  (into {}
        (for [[bthread-name bthread] bthreads]
          [[side bthread-name]
           (reify proto/BThread
             (notify! [_ event]
               (when (not= [side ::stopped] (:type event))
                 (some->> (proto/notify! bthread (inner-event event))
                          (outer-bid side turn))))
             (state [_] (proto/state bthread))
             (label [_] (proto/label bthread))
             (set-state [_ serialized] (proto/set-state bthread serialized)))])))

(defn- from-outside
  "Clicks, messages and answers wait until both programs have nothing else to do. Each only
  meets the other through messages, so it does not matter in which order they work until
  then."
  [bthread]
  (b/with-priority bp/external-priority bthread))

(defn- in-turn
  "Put `{name bthread}` on a side. When several want something at once, `:forwards` and
  `:backwards` are the orders in which they get it."
  [side order bthreads]
  (let [names (cond-> (sort-by pr-str (keys bthreads))
                (= :backwards order) reverse)]
    (into {}
          (map-indexed (fn [i bthread-name]
                         (on-side side (/ i 1000) (select-keys bthreads [bthread-name]))))
          names)))

;; The page, as HTML

(defn parse ^Document [html]
  (let [document (Jsoup/parseBodyFragment html)]
    (.prettyPrint (.outputSettings document) false)
    document))

(defn- html-of [^Document document]
  (.html (.body document)))

(defn- set-member!
  [^Element element member value]
  (cond
    (= "innerHTML" member) (.html element ^String value)
    (= "textContent" member) (.text element value)
    (= "scrollTop" member) nil
    (boolean? value) (.attr element ^String member (boolean value))
    :else (.attr element ^String member (str value))))

(def ^:private apply-ops
  "The same few happen on many paths."
  (memoize
   (fn [html-before ops]
     (let [document (parse html-before)]
       (doseq [{:keys [selector kind member value args]} ops
               element (.select document ^String selector)]
         (case [kind member]
           [:call "setAttribute"] (.attr ^Element element ^String (first args)
                                         ^String (str (second args)))
           [:call "removeAttribute"] (.removeAttr ^Element element (first args))
           [:call "focus"] nil
           (set-member! element member value)))
       (html-of document)))))

(def select
  "The elements of a page that a CSS selector matches."
  (memoize
   (fn [html selector]
     (vec (.select (parse html) ^String selector)))))

(defn text
  "The text of the elements that a CSS selector matches."
  [html selector]
  (str/join " " (map #(.text ^Element %) (select html selector))))

(defn- without-query-number
  "Rows and groups have the number of the query in their address, which depends on how the
  page came about."
  [attribute value]
  (case attribute
    ("data-row" "data-group") (str/replace value #"^\d+" "n")
    "pavlov-send" (str/replace value #"(:(?:row|group) \[)\d+" "$1n")
    value))

(defn looks
  "What a page looks like and does, as `[tag attributes text]` for each element. Two pages
  that are the same to a user have the same, so this leaves out what is in hidden ones."
  [html]
  (for [^Element element (.getAllElements (.body (parse html)))
        :when (nil? (.closest element "[hidden]"))
        :let [attributes (into (sorted-map)
                               (map (fn [attribute]
                                      (let [[k v] ((juxt key val) attribute)]
                                        [k (without-query-number k (str v))])))
                               (.attributes element))]]
    [(.tagName element)
     (cond-> attributes
       ;; What a button that is off would send if it were on.
       (= "true" (get attributes "aria-disabled")) (dissoc "pavlov-send"))
     (str (.ownText element) (.data element))]))

;; The user

(def ^:private act
  "What a click, or an input with a new value, does: `{:html :event}`. Nil if the user cannot
  do that, because it is not there, hidden or switched off."
  (memoize
   (fn [html-before {:keys [on value]}]
     (let [document (parse html-before)
           ^Element element (first (.select document ^String on))
           event-type (when element
                        (.attr element (if value "pavlov-on-change" "pavlov-on-click")))]
       (when (and (seq event-type)
                  (nil? (.closest element "[hidden], [inert], [disabled]")))
         (when (= "checkbox" (.attr element "type"))
           (.attr element "checked" (not (.hasAttr element "checked"))))
         (when value
           (.attr element "value" ^String value))
         {:html (html-of document)
          :event (cond-> {:type (keyword (subs event-type 1))
                          :pavlov-send (.attr element "pavlov-send")
                          :pavlov-grid (.attr element "pavlov-grid")}
                   value (assoc :dom/input {:value value}))})))))

(defn- attempt
  "What comes of an action, if the user can do it now."
  [html grid-ids {:keys [link] :as action}]
  (if link
    {:html html
     :fragment link
     :event {:type :data-grid.client/address-opened
             :views (address/fragment->views grid-ids link)}}
    (act html action)))

(defn- make-page-bthread
  "The page and its user, who does any of the `actions`, each once, and no more than `clicks`
  in all. `actions` is a map from a name to `{:on selector}` for a click, `{:on selector
  :value text}` for an input, or `{:link fragment}`. `:unlinked? true` is for one whose
  result is not in the address, so that a new connection does not have it.

  When nothing else can happen it announces `::settled`, with the page."
  [grid-ids html fragment actions clicks]
  (b/step
   (fn [state {:keys [type] :as event}]
     (let [before (or state {:html html :fragment fragment :did [] :possible {}
                             :connected? false :unlinked? false :lost nil})
           state (case type
                   :pavlov.web.dom/ops
                   (update before :html apply-ops (:ops event))

                   :data-grid.client/address-changed
                   (assoc before :fragment (:fragment event))

                   :pavlov.web.server/connected
                   (assoc before :connected? true)

                   :pavlov.web.server/disconnected
                   (assoc before
                          :connected? false
                          :unlinked? false
                          :lost (select-keys before [:fragment :did]))

                   ;; The user's own action.
                   (:data-grid.client/message :data-grid.client/copy-requested
                    :data-grid.client/address-opened)
                   (let [action-name (get (:possible before) event)
                         action (get actions action-name)
                         {:keys [html fragment]} (attempt (:html before) grid-ids action)]
                     (cond-> (-> before
                                 (assoc :html html)
                                 (update :did conj action-name))
                       fragment (assoc :fragment fragment)
                       (:unlinked? action) (assoc :unlinked? true)))

                   before)
           possible (when (< (count (:did state)) clicks)
                      (into {}
                            (for [[action-name action] (apply dissoc actions (:did state))
                                  :let [{:keys [event]} (attempt (:html state) grid-ids
                                                                 action)]
                                  :when event]
                              [event action-name])))
           state (assoc state :possible possible)]
       [state
        {:wait-on #{:pavlov.web.dom/ops
                    :data-grid.client/address-changed
                    :pavlov.web.server/connected
                    :pavlov.web.server/disconnected
                    ::settling}
         :priority bp/external-priority
         :request (if (= ::settling type)
                    #{(-> state (dissoc :possible) (assoc :type ::settled))}
                    (set (keys possible)))}]))))

;; The network

(defn- as-read
  "An event as the browser reads it. Squint has no keywords, so a grid's ID is a string."
  [event]
  (cond-> event
    (:grid/id event) (update :grid/id name)))

(defn- make-network-bthread
  "Connect, deliver and fail, no more than `drops` times. All that is on its way to one side
  arrives at once, so that not each of the many DOM ops makes for more orders to try.
  `make-server` returns the bthreads of a new server program, on their side, and
  `parse-event` is what it does with a message."
  [make-server parse-event drops]
  (b/step
   (fn [state {:keys [type event] :as full-event}]
     (let [state
           (or state {:server? false :browser? false :connecting? false
                      :to-server [] :to-browser [] :drops drops})
           {:keys [server? browser? connecting? to-server to-browser drops going] :as state}
           (case type
             ::connecting (assoc state :server? true :connecting? true
                                 :to-browser [::connected])

             [:browser :pavlov.web.server/connected]
             (-> state
                 (assoc :browser? true :connecting? false)
                 (update :to-browser subvec 1))

             [:browser :pavlov.web.server/event-received]
             (-> state
                 (update :to-browser subvec 1)
                 (assoc :going :to-browser))

             ;; As the bridge does, it drops what cannot be sent.
             [:browser :pavlov.web.server/send-event]
             (cond-> state
               (and (:server? state) (:browser? state)) (update :to-server conj event))

             [:server :pavlov.web.server/send-event]
             (update state :to-browser conj (as-read event))

             [:server ::stopped]
             (-> state
                 (assoc :server? false :to-server [])
                 (update :drops dec))

             [:browser :pavlov.web.server/disconnected]
             (assoc state :browser? false :connecting? false :to-browser [])

             ::delivered
             (-> state
                 (update :to-server subvec 1)
                 (assoc :going :to-server))

             state)
           state (cond-> state
                   (empty? (get state going)) (assoc :going nil))
           waiting {:wait-on #{[:browser :pavlov.web.server/send-event]
                               [:server :pavlov.web.server/send-event]}
                    :priority bp/external-priority}
           now (assoc waiting :priority 0)
           ;; After all that a message leads to, and before anything from outside.
           next-message (assoc waiting :priority -1000)
           message (first to-server)
           arriving (first to-browser)]
       [state
        (case type
          ;; The server is there before the browser knows that it is connected.
          ::connecting
          (assoc now
                 :bthreads (make-server)
                 :request #{{:type [:server :pavlov.web.server/connected]}})

          ::delivered
          (let [parsed (parse-event (:message full-event))]
            (assoc now :request
                   (if parsed
                     #{(outer-event :server parsed)}
                     #{{:type ::refused
                        :message (:message full-event)
                        :invariant-violated true}})))

          (cond
            (and (= :to-server going) message)
            (assoc next-message :request #{{:type ::delivered :message message}})

            (and (= :to-browser going) arriving)
            (assoc next-message :request
                   #{{:type [:browser :pavlov.web.server/event-received]
                      :event arriving}})

            :else
            (assoc waiting :request
                 (cond-> #{}
                   (not (or browser? connecting?))
                   (conj {:type ::connecting})

                   message
                   (conj {:type ::delivered :message message})

                   arriving
                   (conj (if (= ::connected arriving)
                           {:type [:browser :pavlov.web.server/connected]}
                           {:type [:browser :pavlov.web.server/event-received]
                            :event arriving}))

                   (and server? (pos? drops))
                   (conj {:type [:server ::stopped]})

                   (and (or browser? connecting?) (not server?))
                     (conj {:type [:browser :pavlov.web.server/disconnected]})))))]))))

;; The database, the clipboard and the clock

(defn- make-database-bthread
  "Answer each query with `answer`, and also with a failure if `fails?`. A newer query cancels
  an older one. `model-test` has the answers that come after that."
  [answer fails?]
  (b/step
   (fn [_state {:keys [type purpose group] id :request/id :as event}]
     [nil
      (cond-> {:wait-on #{:data-grid/query-requested}}
        (= :data-grid/query-requested type)
        (assoc :bthreads
               (let [query (select-keys event [:grid/id :purpose :group :request/id])]
                 {[:answer (:grid/id event) purpose group id]
                  (from-outside
                   (b/scenario
                    [{:request
                      (cond-> #{(merge query (answer event))}
                        fails? (conj (assoc query
                                            :type :data-grid/query-failed
                                            :reason :error)))}]
                    {:until-where {:data-grid/query-requested
                                   (select-keys event [:grid/id :purpose :group])}}))})))])))

(defn- make-clipboard-bthread
  []
  (b/scenario
   [{:wait-on #{:data-grid.client/copy-loaded}}
    (fn [{:keys [event]}]
      {:bid {:request #{{:type :data-grid.client/copy-finished
                         :written? (some? (:text event))}}}
       :next-step :first})]))

(defn- make-copy-clock-bthread
  []
  (b/scenario
   [{:wait-on #{:data-grid.client/copied}}
    (fn [_]
      {:bid {:request #{{:type :data-grid.client/copied-long-ago}}}
       :next-step :first})]))

(defn- make-outage-clock-bthread
  "Say that an outage lasts, as soon as there is one."
  []
  (b/step
   (fn [_state {:keys [type]}]
     [nil (cond-> {:wait-on #{:data-grid.client/grids-stopped
                              :data-grid.client/grids-resumed}}
            (= :data-grid.client/grids-stopped type)
            (assoc :request #{{:type :data-grid.client/outage-lasted}}))])))

(defn make-bthreads
  "Return `{:bthreads :environment-bthreads}` for the model checker.

  - `:page` is from `grid/make-page`, and `:html` is what the browser loads
  - `:answer` takes a query, and returns the event that answers it
  - `:fails?` is true if the database can also fail
  - `:drops` is how often the connection can fail
  - `:order` is `:forwards` or `:backwards`, for those that want something at once
  - `:fragment` is the part of the page's address after the `#`
  - `:actions` are what the user can do, for `make-page-bthread`, and `:clicks` how much"
  [{:keys [page html answer fails? drops order fragment actions clicks]
    :or {drops 0 order :forwards fragment "" actions {} clicks 0}}]
  (let [grid-ids (mapv name (keys (:grids page)))
        make-server
        (fn []
          (in-turn :server order
                   (assoc (#'grid/make-page-bthreads page {})
                          :database (make-database-bthread answer fails?))))]
    {:bthreads
     (in-turn :browser order
              (client/make-bthreads
               {:grid-ids grid-ids
                :views (address/fragment->views grid-ids fragment)
                :address? true}))
     :environment-bthreads
     (merge
      (on-side :browser 0
               (assoc (update-vals {:clipboard (make-clipboard-bthread)
                                    :copy-clock (make-copy-clock-bthread)}
                                   from-outside)
                      :outage-clock (make-outage-clock-bthread)
                      :page (make-page-bthread grid-ids (html-of (parse html))
                                               fragment actions clicks)))
      {:network (make-network-bthread make-server (#'grid/make-event-parser page) drops)
       :settling {:request #{{:type [:browser ::settling]}} :priority ##-Inf}})}))
