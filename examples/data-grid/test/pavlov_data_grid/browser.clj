(ns pavlov-data-grid.browser
  "Stands in for a browser: it keeps what the server's DOM ops set, and sends what
  a click would send."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [is]]
            [pavlov-data-grid.grid :as grid]
            [ring.websocket]))

(defn wait-for
  "Return the first true value of `f`, or nil after ten seconds."
  [f]
  (loop [attempts 1000]
    (or (f)
        (when (pos? attempts)
          (Thread/sleep 10)
          (recur (dec attempts))))))

(defn- apply-op
  "An op can be for several selectors, with a comma between them."
  [dom {:keys [selector kind member value args]}]
  (reduce (fn [dom selector]
            (case [kind member]
              [:call "setAttribute"] (assoc-in dom [selector (first args)] (second args))
              [:call "removeAttribute"] (update dom selector dissoc (first args))
              (assoc-in dom [selector member] value)))
          dom
          (str/split selector #", ")))

(defn dom
  "What the ops sent so far have set, as `{selector {property value}}`."
  [{:keys [!payloads]}]
  (->> @!payloads
       (map edn/read-string)
       (mapcat :ops)
       (reduce apply-op {})))

(defn property
  "The value of an attribute or property on `class` in a grid."
  [browser grid-id class member]
  (get-in (dom browser)
          [(str "[data-grid-id=\"" (name grid-id) "\"] ." class) member]))

(defn body [browser grid-id]
  (property browser grid-id "data-grid__body" "innerHTML"))

(defn status [browser grid-id]
  (property browser grid-id "data-grid__status" "textContent"))

(defn state
  "The state of the rows, as CSS sees it."
  [browser grid-id]
  (property browser grid-id "data-grid__frame" "data-state"))

(defn total [browser grid-id]
  (property browser grid-id "data-grid__total" "textContent"))

(defn page-number [browser grid-id]
  (property browser grid-id "data-grid__page-number" "value"))

(defn ids
  "The first cell of each row shown."
  [browser grid-id]
  (mapv (comp parse-long second)
        (re-seq #"role=\"row\">(?:<div class=\"[^\"]*data-grid__lead\".*?</div>)?<div[^>]*>(\d+)<"
                ;; Whatever other attributes the row has
                (str/replace (or (body browser grid-id) "")
                             #"role=\"row\"[^>]*>" "role=\"row\">"))))

(defn loaded?
  "True when the grid waits for nothing."
  [browser grid-id]
  (and (= "false" (property browser grid-id "data-grid__table" "aria-busy"))
       (not (contains? #{nil "Counting"} (total browser grid-id)))))

(defn wait-until-loaded [browser & grid-ids]
  (is (wait-for #(every? (partial loaded? browser) grid-ids))))

(defn send!
  "Send a message as the browser's program does."
  [{:keys [listener]} message]
  ((:on-message listener) ::websocket (pr-str message)))

(defn click!
  "Press a button. One without `pavlov-on-click` sends nothing. Return true if
  something was sent."
  [browser grid-id class]
  (when (property browser grid-id class "pavlov-on-click")
    (send! browser {:type "data-grid.client/message"
                    :event (property browser grid-id class "pavlov-send")})
    true))

(defn enter!
  "Put `value` in an input whose event is `event-type`."
  [browser grid-id event-type value]
  (send! browser {:type "data-grid.client/message"
                  :event (pr-str {:type event-type :grid/id grid-id})
                  :value value}))

(defn resume!
  "Send the view of a link, as `[[name text]]`."
  [browser grid-id params]
  (send! browser {:type "data-grid/resume-requested"
                  :grid/id (name grid-id)
                  :params params}))

(defn answers
  "What the server sent for the clipboard, for each request, as `[count text]`."
  [{:keys [!payloads]}]
  (->> @!payloads
       (map edn/read-string)
       (filter #(= :data-grid.client/copy-answered (:type %)))
       (mapv (juxt :count :text))))

(defn view
  "The view that the server last confirmed, or nil if there was no need to."
  [{:keys [!payloads]} grid-id]
  (->> @!payloads
       (map edn/read-string)
       (filter #(= [:data-grid.client/view-confirmed grid-id] ((juxt :type :grid/id) %)))
       last
       :params))

(defn with-page
  "Open one WebSocket on a page of `grids`, and call `f` with its browser.

  `options` has the Ring `:request`, the page's own `:bthreads` and
  `:client-events`, and `:views`, a map of grid ID to the view in the page's
  address."
  ([grids f] (with-page grids {} f))
  ([grids {:keys [request bthreads client-events views]} f]
   (let [!payloads (atom [])]
     (with-redefs [ring.websocket/send (fn [_websocket payload]
                                         (swap! !payloads conj payload))]
       (let [page (grid/make-page {:grids grids
                                   :bthreads bthreads
                                   :client-events client-events})
             handler (grid/websocket-handler page)
             listener (:ring.websocket/listener (handler (or request {})))
             browser {:listener listener :!payloads !payloads :page page}]
         ((:on-open listener) ::websocket)
         (doseq [grid-id (keys grids)]
           (resume! browser grid-id (get views grid-id [])))
         (try
           (f browser)
           (finally
             ((:on-close listener) ::websocket 1000 ""))))))))
