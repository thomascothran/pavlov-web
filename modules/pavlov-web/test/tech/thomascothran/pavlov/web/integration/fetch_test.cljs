(ns tech.thomascothran.pavlov.web.integration.fetch-test
  (:require [cljs.test :refer [async deftest is]]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bprogram.proto :as proto]
            [tech.thomascothran.pavlov.bthread :as b]
            [tech.thomascothran.pavlov.io :as io]
            [tech.thomascothran.pavlov.event :as event]
            [tech.thomascothran.pavlov.web.fetch :as fetch]))

(def request-event
  {:type :pavlov.web.fetch/request
   :request/id "request-123"
   :url "/tasks"
   :fetch-opts {:method "POST"}
   :in-flight-event-type :task-form/submit-pending
   :response-event-type :task-form/submit-response
   :error-event-type :task-form/submit-error})

(defn recording-program [!events]
  (reify proto/BProgram
    (submit-event! [_ event] (swap! !events conj event))))

(defn json-response
  "A platform Response, not a fake: its methods throw when called detached from
  the response, as they do in a browser."
  [status body-json]
  (js/Response. body-json
                #js {:status status
                     :headers #js {"content-type" "application/json"}}))

(defn flush-async! [f]
  (js/setTimeout f 0))

(deftest make-fetch-bthread-only-requests-in-flight-event
  (let [bthread (fetch/make-fetch-bthread)]
    (is (= {:wait-on #{:pavlov.web.fetch/request}}
           (b/notify! bthread nil)))
    (is (= {:wait-on #{:pavlov.web.fetch/request}
            :request #{{:type :task-form/submit-pending
                        :request/id "request-123"}}}
           (b/notify! bthread request-event)))))

(deftest make-fetch-bthread-hears-a-request-while-its-own-is-blocked
  (let [bthread (fetch/make-fetch-bthread)]
    (b/notify! bthread nil)
    (b/notify! bthread request-event)
    (is (= #{{:type :task-form/submit-pending
              :request/id "request-456"}}
           (:request (b/notify! bthread
                                (assoc request-event :request/id "request-456")))))))

(deftest fetch-subscriber-routes-requests-through-io-dispatch
  (let [!tasks (atom [])
        !calls (atom [])
        !events (atom [])
        program (recording-program !events)
        subscriber (io/make-subscriber!
                    {:pavlov.web.fetch/request
                     (fetch/make-fetch-handler
                      (fn [& args]
                        (swap! !calls conj args)
                        (js/Promise. (fn [_ _] nil))))}
                    {:dispatch! #(swap! !tasks conj %)})]
    (is (nil? (subscriber {:type :unrelated} program)))
    (is (empty? @!tasks))
    (is (nil? (subscriber request-event program)))
    (is (= 1 (count @!tasks)))
    (is (empty? @!calls) "Dispatch owns effect initiation")
    ((first @!tasks))
    (is (= [["/tasks" {:method "POST"}]] @!calls))
    (is (empty? @!events) "Pending state belongs to the bthread, not the handler")))

(defn await-events!
  "Call `f` once an event has arrived, or after a second without one. Reading a
  real Response body can take more than one turn of the event loop."
  [!events f]
  (let [deadline (+ (js/Date.now) 1000)]
    ((fn poll []
       (if (or (seq @!events)
               (< deadline (js/Date.now)))
         (flush-async! f)
         (js/setTimeout poll 1))))))

(defn run-fetch! [fetch! on-events]
  (let [!events (atom [])
        subscriber (io/make-subscriber!
                    {:pavlov.web.fetch/request (fetch/make-fetch-handler fetch!)})]
    (subscriber request-event (recording-program !events))
    (await-events! !events #(on-events @!events))))

(defn check-outcome! [fetch! expected done]
  (run-fetch! fetch!
              (fn [events]
                (is (= [expected] events))
                (done))))

(deftest fetch-subscriber-submits-response-event-for-2xx
  (async done
         (check-outcome!
          (fn [_ _]
            (js/Promise.resolve
             (json-response 201 "{\"task/id\":123,\"task-name\":\"Take out trash\"}")))
          {:type :task-form/submit-response :request/id "request-123"
           :status 201 :ok true :headers {"content-type" "application/json"}
           :body {:task/id 123 :task-name "Take out trash"}}
          done)))

(deftest fetch-subscriber-submits-response-event-for-4xx
  (async done
         (check-outcome!
          (fn [_ _]
            (js/Promise.resolve
             (json-response 422 "{\"errors\":{\"task-name\":[\"Too short\"]}}")))
          {:type :task-form/submit-response :request/id "request-123"
           :status 422 :ok false :headers {"content-type" "application/json"}
           :body {:errors {:task-name ["Too short"]}}}
          done)))

(defn response-with [status body content-type]
  (js/Response. body #js {:status status
                          :headers #js {"content-type" content-type}}))

(deftest text-reply-is-a-response-with-a-string-body
  (async done
         (check-outcome!
          (fn [_ _]
            (js/Promise.resolve (response-with 200 "saved" "text/plain")))
          {:type :task-form/submit-response :request/id "request-123"
           :status 200 :ok true :headers {"content-type" "text/plain"}
           :body "saved"}
          done)))

(deftest server-error-page-is-a-response-with-its-status
  (async done
         (check-outcome!
          (fn [_ _]
            (js/Promise.resolve
             (response-with 500 "<h1>Server error</h1>" "text/html")))
          {:type :task-form/submit-response :request/id "request-123"
           :status 500 :ok false :headers {"content-type" "text/html"}
           :body "<h1>Server error</h1>"}
          done)))

(deftest reply-without-content-is-a-response-with-a-nil-body
  (async done
         (check-outcome!
          (fn [_ _]
            (js/Promise.resolve (js/Response. nil #js {:status 204})))
          {:type :task-form/submit-response :request/id "request-123"
           :status 204 :ok true :headers {} :body nil}
          done)))

(deftest empty-reply-labelled-as-json-is-a-response-with-a-nil-body
  (async done
         (check-outcome!
          (fn [_ _] (js/Promise.resolve (json-response 200 "")))
          {:type :task-form/submit-response :request/id "request-123"
           :status 200 :ok true :headers {"content-type" "application/json"}
           :body nil}
          done)))

(deftest json-content-types-with-parameters-or-a-suffix-are-parsed
  (async done
         (check-outcome!
          (fn [_ _]
            (js/Promise.resolve
             (response-with 400 "{\"title\":\"Bad\"}"
                            "Application/Problem+JSON; charset=utf-8")))
          {:type :task-form/submit-response :request/id "request-123"
           :status 400 :ok false
           :headers {"content-type" "Application/Problem+JSON; charset=utf-8"}
           :body {:title "Bad"}}
          done)))

(deftest cancelled-request-is-an-error-named-abort-error
  (async done
         (let [controller (js/AbortController.)]
           (.abort controller)
           (run-fetch!
            (fn [_ _]
              ;; The real fetch, which rejects before it connects.
              (js/globalThis.fetch "http://localhost:1/"
                                   #js {:signal (.-signal controller)}))
            (fn [events]
              (is (= [:task-form/submit-error] (mapv :type events)))
              (is (= "AbortError" (get-in (first events) [:error :name])))
              (is (not (contains? (first events) :status)))
              (done))))))

(deftest request-cancelled-with-a-reason-reports-the-reason
  (async done
         (check-outcome!
          (fn [_ _] (js/Promise.reject "page closed"))
          {:type :task-form/submit-error :request/id "request-123"
           :error {:message "page closed"}}
          done)))

(deftest request-cancelled-with-null-still-ends-with-an-error
  (async done
         (run-fetch!
          (fn [_ _] (js/Promise.reject nil))
          (fn [events]
            (is (= [:task-form/submit-error] (mapv :type events)))
            (done)))))

(deftest fetch-subscriber-submits-error-for-network-rejection
  (async done
         (check-outcome!
          (fn [_ _] (js/Promise.reject (js/TypeError. "network unavailable")))
          {:type :task-form/submit-error :request/id "request-123"
           :error {:name "TypeError" :message "network unavailable"}}
          done)))

(deftest fetch-subscriber-submits-error-for-synchronous-fetch-throw
  (async done
         (check-outcome!
          (fn [_ _] (throw (js/Error. "invalid request")))
          {:type :task-form/submit-error :request/id "request-123"
           :error {:name "Error" :message "invalid request"}}
          done)))

(deftest fetch-subscriber-submits-error-for-json-rejection
  (async done
         (run-fetch!
          (fn [_ _]
            (js/Promise.resolve (json-response 200 "not json")))
          (fn [events]
            (is (= [{:type :task-form/submit-error :request/id "request-123"
                     :status 200 :headers {"content-type" "application/json"}}]
                   (mapv #(dissoc % :error) events)))
            (is (= "SyntaxError" (get-in (first events) [:error :name])))
            ;; The wording belongs to the JavaScript engine.
            (is (re-find #"JSON" (str (get-in (first events) [:error :message]))))
            (done)))))

(deftest fetch-handler-uses-supplied-completion-callback
  (async done
         (let [!completions (atom [])
               handler (fetch/make-fetch-handler
                        (fn [_ _] (js/Promise.reject (js/Error. "offline"))))]
           (handler {:event request-event
                     :on-complete! #(swap! !completions conj %)})
           (flush-async!
            (fn []
              (is (= [{:event {:type :task-form/submit-error
                               :request/id "request-123"
                               :error {:name "Error" :message "offline"}}}]
                     @!completions))
              (done))))))

(deftest make-fetch-fn-preserves-legacy-pending-and-outcome-contract
  (async done
         (let [!events (atom [])
               subscriber (fetch/make-fetch-fn
                           #(swap! !events conj %)
                           (fn [_ _] (js/Promise.reject (js/Error. "offline"))))]
           (subscriber request-event nil)
           (flush-async!
            (fn []
              (is (= [{:type :task-form/submit-pending :request/id "request-123"}
                      {:type :task-form/submit-error :request/id "request-123"
                       :error {:name "Error" :message "offline"}}]
                     @!events))
              (done))))))

(defn- request-on-submit []
  (b/step (fn [_ event]
            [nil (cond-> {:wait-on #{:submit}}
                   (= :submit event) (assoc :request #{request-event}))])))

(deftest composed-program-selects-pending-before-fetch-outcome
  (async done
         (let [!selected (atom [])
               !calls (atom [])
               subscriber (io/make-subscriber!
                           {:pavlov.web.fetch/request
                            (fetch/make-fetch-handler
                             (fn [& args]
                               (swap! !calls conj args)
                               (js/Promise.reject (js/Error. "offline"))))})
               program (bp/make-program!
                        {:fetch-state (fetch/make-fetch-bthread)
                         :request (request-on-submit)}
                        {:subscribers {:fetch subscriber
                                       :record (fn [event _]
                                                 (swap! !selected conj (event/type event)))}})]
           (bp/submit-event! program :submit)
      ;; Allow the request's asynchronous completion and its queued outcome to run.
           (flush-async!
            (fn []
              (flush-async!
               (fn []
                 (is (= [["/tasks" {:method "POST"}]] @!calls))
                 (is (= [:submit :pavlov.web.fetch/request
                         :task-form/submit-pending :task-form/submit-error]
                        @!selected))
                 (bp/stop! program)
                 (done))))))))

(deftest blocked-request-does-not-start-fetch
  (async done
         (let [!calls (atom [])
               program (bp/make-program!
                        {:fetch-state (fetch/make-fetch-bthread)
                         :request (request-on-submit)
                         :block (b/step (fn [_ _]
                                          [nil {:block #{:pavlov.web.fetch/request}}]))}
                        {:subscribers
                         {:fetch (io/make-subscriber!
                                  {:pavlov.web.fetch/request
                                   (fetch/make-fetch-handler
                                    (fn [& args] (swap! !calls conj args)))})}})]
           (bp/submit-event! program :submit)
           (flush-async!
            (fn []
              (is (empty? @!calls))
              (bp/stop! program)
              (done))))))
