(ns tech.thomascothran.pavlov.web.fetch
  (:require [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.event :as event]
            [tech.thomascothran.pavlov.web.dom.interop :as interop]))

#?(:cljs
   (defn- headers->map
     [headers]
     (let [entries (cond
                     (nil? headers) nil
                     (fn? (.-entries headers)) (.entries headers)
                     :else (js/Object.entries headers))]
       (reduce (fn [acc entry]
                 (assoc acc (aget entry 0) (aget entry 1)))
               {}
               (interop/collection-seq entries)))))

#?(:squint
   (defn- json->data
     [value]
     ;; Squint already represents parsed JSON as its native map/vector data.
     value)
   :cljs
   (defn- json->data
     [value]
     (js->clj value :keywordize-keys true)))

#?(:cljs
   (defn- error->data
     [error]
     ;; A request can be cancelled with any value, including null.
     (let [error-name (some-> error .-name)]
       (cond-> {:message (or (some-> error .-message) (str error))}
         error-name (assoc :name error-name)))))

#?(:cljs
   (defn- rejected-fetch-event
     [{:keys [request/id error-event-type]} error]
     {:type error-event-type
      :request/id id
      :error (error->data error)}))

#?(:cljs
   (defn- json-content?
     [headers]
     (boolean (re-find #"(?i)^\s*application/([^;\s]+\+)?json\s*(;|$)"
                       (get headers "content-type" "")))))

#?(:cljs
   (defn- parse-body
     [headers text]
     (cond
       (= "" text) nil
       (json-content? headers) (json->data (js/JSON.parse text))
       :else text)))

#?(:cljs
   (defn- received-response-event
     [{:keys [request/id response-event-type] :as event} response text]
     (let [status (.-status response)
           headers (headers->map (.-headers response))]
       (try
         {:type response-event-type
          :request/id id
          :status status
          :ok (.-ok response)
          :headers headers
          :body (parse-body headers text)}
         (catch :default error
           (assoc (rejected-fetch-event event error)
                  :status status
                  :headers headers))))))

(defn- pending-event
  [{:keys [request/id in-flight-event-type]}]
  {:type in-flight-event-type
   :request/id id})

#?(:cljs
   (defn- submit-fetch-follow-up!
     [submit-event! event request-promise]
     (-> request-promise
         (.then (fn [response]
                  (-> (.text response)
                      (.then #(received-response-event event response %)))))
         (.catch #(rejected-fetch-event event %))
         ;; Last, so that an exception thrown by the program is not reported as
         ;; a failed request.
         (.then submit-event!))))

(defn make-fetch-handler
  "Create a browser Fetch handler for `io/make-subscriber!`.

   Register under `:pavlov.web.fetch/request`. Receives
   `{:event request-event :on-complete! callback}` and reports a correlated
   response or error through `callback` as `{:event outcome-event}`.

   Every HTTP reply is a response, with `:status`, `:ok`, `:headers` and
   `:body`, so check `:ok` before treating the request as successful. The body
   is parsed if the reply is labelled as JSON, `nil` if it is empty, and
   otherwise a string.

   An error means that there is no usable reply: the connection failed, the
   request was cancelled, Fetch threw, or a reply labelled as JSON did not parse.
   It has `:error {:name ... :message ...}`; the name is `AbortError` for a
   request cancelled without a reason. A reply that did not parse also has
   `:status` and `:headers`.

   Starts asynchronous work and returns promptly. Pending state is requested by
   `make-fetch-bthread`, not submitted by this handler. The injected `fetch!`
   takes URL and native Fetch options and returns a Promise."
  [fetch!]
  (fn [{:keys [event on-complete!]}]
    #?(:cljs
       (let [submit! #(on-complete! {:event %})]
         (try
           (submit-fetch-follow-up! submit! event
                                   (fetch! (:url event) (:fetch-opts event)))
           (catch :default error
             (submit! (rejected-fetch-event event error)))))
       :clj
       (throw (ex-info "Fetch handler is only available in JavaScript" {})))
    nil))

(defn make-fetch-fn
  "Legacy subscriber wrapper using an explicit submit function.

   Submits pending state directly, then delegates IO to `make-fetch-handler`.
   For new programs use an IO subscriber plus `make-fetch-bthread` instead;
   do not install both paths for the same request."
  [submit-event! fetch!]
  (let [handler (make-fetch-handler fetch!)]
    (fn [event _]
      (submit-event! (pending-event event))
      (handler {:event event
                :on-complete! #(submit-event! (:event %))}))))

(defn- fetch-request?
  [event]
  (and (some? event)
       (= :pavlov.web.fetch/request (event/type event))))

(defn make-fetch-bthread
  "Request correlated pending state when a Fetch request is selected.

   This bthread performs no IO. Register `make-fetch-handler` with
   `io/make-subscriber!` to execute requests and report outcomes."
  []
  (b/scenario
   ;; One step, so that it still hears requests while its own is blocked.
   [(fn [{:keys [event]}]
      {:bid (cond-> {:wait-on #{:pavlov.web.fetch/request}}
              (fetch-request? event)
              (assoc :request #{(pending-event event)}))
       :next-step :current})]))
