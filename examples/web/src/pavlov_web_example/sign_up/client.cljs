(ns pavlov-web-example.sign-up.client
  "A form that is saved with Fetch. The page has no WebSocket."
  (:require [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.io :as io]
            [tech.thomascothran.pavlov.web.dom :as dom]
            [tech.thomascothran.pavlov.web.fetch :as fetch]))

(def page-id :sign-up)

(defn- set-status-event
  [text]
  {:type :pavlov.web.dom/op
   :selector "#sign-up-status"
   :kind :set
   :member "textContent"
   :value text})

(defn- save-event
  [values]
  {:type :pavlov.web.fetch/request
   :request/id "sign-up"
   :url "/sign-up/submissions"
   :fetch-opts #js {:method "POST"
                    :headers #js {"content-type" "application/json"
                                  "accept" "application/json"}
                    :body (js/JSON.stringify (clj->js values))}
   :in-flight-event-type :sign-up/saving
   :response-event-type :sign-up/save-response
   :error-event-type :sign-up/save-failed})

(def ^:private failure-text "Could not sign up.")

(defn- response-text
  "The server replied, but it may have rejected the form."
  [{:keys [ok body]}]
  (if ok
    (:message body)
    failure-text))

(defn- on-event
  "Bthread that requests `(f event)` each time an event of `event-type` occurs."
  [event-type f]
  (b/scenario
   [(fn [{:keys [state]}]
      {:bid {:wait-on #{(:event-type state)}}})
    (fn [{:keys [event state]}]
      {:bid {:request #{((:f state) event)}}
       :next-step :first})]
   {:initial-state {:event-type event-type
                    :f f}}))

(defn- make-bthreads
  []
  {:dom-op (dom/make-dom-op-bthread)
   :dom-event-redirect (dom/make-dom-event-redirect-bthread)
   :fetch-state (fetch/make-fetch-bthread)
   :save (on-event :sign-up/submitted
                   #(save-event (get-in % [:dom/form :values])))
   :show-saving (on-event :sign-up/saving
                          (fn [_event] (set-status-event "Saving...")))
   :show-response (on-event :sign-up/save-response
                            #(set-status-event (response-text %)))
   :show-failure (on-event :sign-up/save-failed
                           (fn [_event] (set-status-event failure-text)))})

(defn init!
  []
  (let [program (bp/make-program!
                 (make-bthreads)
                 {:subscribers
                  {:http (io/make-subscriber!
                          {:pavlov.web.fetch/request
                           ;; Under Squint, js/fetch would be the namespace alias.
                           (fetch/make-fetch-handler js/globalThis.fetch)})}})]
    (dom/attach-dom-events! {:submit! #(bp/submit-event! program %)})
    {:program program}))

(defn mounted?
  []
  (= "sign-up"
     (.getAttribute (.-body js/document) "data-pavlov-page")))

(def page
  {:page-id page-id
   :mounted? mounted?
   :init! init!})
