(ns pavlov-web-example.integration.routes-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [pavlov-web-example.server :as server]))

(defn- response-for [uri]
  ((server/app-handler) {:request-method :get
                         :uri uri}))

(deftest browser-only-route-serves-static-shell
  (let [{:keys [status headers body]} (response-for "/browser-only")
        content-type (or (get headers "content-type") "")
        body (or body "")]
    (is (= 200 status))
    (is (string? body))
    (is (str/starts-with? content-type "text/html"))
    (is (str/includes? body "id=\"browser-only-root\""))
    (is (str/includes? body "id=\"simple-web-page-form\""))
    (is (str/includes? body "id=\"simple-web-page-input\""))
    (is (str/includes? body "pavlov-on-input=\":browser-only/input\""))
    (is (str/includes? body "pavlov-on-reset=\":browser-only/reset\""))
    (is (str/includes? body "id=\"telemetry-grid-search\""))
    (is (str/includes? body "pavlov-on-input=\":grid/search-input\""))
    (is (str/includes? body "data-browser-only-status"))
    (is (str/includes? body "NEURAL_TELEMETRY_LOG"))
    (is (str/includes? body "SYNTH-NODE-042"))
    (is (str/includes? body "pavlov-on-click=\":grid/sort-clicked\""))
    (is (str/includes? body "pavlov-capture-selector=\"#telemetry-grid-body > [data-grid-row], #telemetry-grid-body > [data-grid-row] > [pavlov-node-id-sort-value]\""))
    (is (str/includes? body "id=\"telemetry-row-042\""))
    (is (str/includes? body "pavlov-latency-sort-value=\"12.5\""))
    (is (str/includes? body "pavlov-search-value=\"SYNTH-NODE-042 syncing degraded pavlov/tcp l4_partial\""))
    (is (str/includes? body "data-grid-row"))
    (is (str/includes? body "/js/main.js"))))

(deftest game-of-life-route-serves-static-shell
  (let [{:keys [status headers body]} (response-for "/game-of-life")
        content-type (or (get headers "content-type") "")
        body (or body "")]
    (is (= 200 status))
    (is (string? body))
    (is (str/starts-with? content-type "text/html"))
    (is (str/includes? body "PAVLOV_OS"))
    (is (str/includes? body "CONTROL_PANEL"))
    (is (str/includes? body "id=\"tailwind-config\""))
    (is (str/includes? body "id=\"game-of-life-root\""))
    (is (str/includes? body "data-pavlov-page=\"game-of-life\""))
    (is (str/includes? body "data-game-of-life-status"))
    (is (str/includes? body "id=\"game-of-life-start-button\""))
    (is (str/includes? body "id=\"game-of-life-pause-button\""))
    (is (str/includes? body "id=\"game-of-life-reset-button\""))
    (is (str/includes? body "data-game-of-life-board"))
    (is (str/includes? body "data-game-of-life-cell"))
    (is (str/includes? body "pavlov-on-click=\":game-of-life/cell-clicked\""))
    (is (str/includes? body "data-row=\"1\""))
    (is (str/includes? body "data-col=\"2\""))
    (is (str/includes? body "/js/main.js"))))

(deftest squint-routes-load-the-module-bundle-without-the-shadow-bundle
  (doseq [uri ["/browser-only-squint" "/game-of-life-squint"]]
    (let [{:keys [status body]} (response-for uri)]
      (is (= 200 status))
      (is (str/includes? body "type=\"module\""))
      (is (str/includes? body "/js-squint/main.js"))
      (is (not (str/includes? body "/js/main.js"))))))

(deftest missing-route-falls-through-to-default-404
  (let [{:keys [status]} (response-for "/missing")]
    (is (= 404 status))))

(deftest squint-routes-load-the-module-bundle-without-the-shadow-bundle
  (doseq [uri ["/browser-only-squint" "/game-of-life-squint"]]
    (let [{:keys [status body]} (response-for uri)]
      (is (= 200 status))
      (is (str/includes? body "type=\"module\""))
      (is (str/includes? body "/js-squint/main.js"))
      (is (not (str/includes? body "/js/main.js"))))))

(deftest browser-only-websocket-route-exposes-ring-websocket-listener
  (let [response (response-for "/browser-only/ws/")
        listener (:ring.websocket/listener response)]
    (testing "the example app exposes a websocket handler at the mounted browser-only path"
      (is (map? response))
      (is (map? listener))
      (is (fn? (:on-open listener)))
      (is (fn? (:on-message listener))))))

(defn- connect
  "Request a websocket route as a page on `origin` would."
  ([uri origin]
   (connect {} uri origin))
  ([app-options uri origin]
   ((server/app-handler app-options)
    {:request-method :get
     :uri uri
     :headers (cond-> {"host" "example.test:5080"}
                origin (assoc "origin" origin))})))

(deftest websocket-routes-refuse-other-websites
  (doseq [uri ["/browser-only/ws/" "/game-of-life/ws/"]]
    (testing uri
      (doseq [origin ["http://evil.test"
                      "http://example.test"
                      "http://example.test:9999"
                      "http://example.test:5080.evil.test"
                      "http://evil.test/example.test:5080"
                      "http://evil.test@example.test:5080"
                      "null"
                      "not an origin"]]
        (let [response (connect uri origin)]
          (is (= 403 (:status response)) origin)
          (is (nil? (:ring.websocket/listener response)) origin)))
      (testing "the page's own site may connect, also behind an HTTPS proxy"
        (doseq [origin ["http://example.test:5080"
                        "https://example.test:5080"
                        "http://EXAMPLE.test:5080"]]
          (is (map? (:ring.websocket/listener (connect uri origin))) origin)))
      (testing "only browsers send an origin, so there is nothing to compare"
        (is (map? (:ring.websocket/listener (connect uri nil))))))))

(deftest websocket-routes-accept-configured-origins
  (let [options {:allowed-origins #{"https://app.example.test"}}
        uri "/game-of-life/ws/"]
    (is (map? (:ring.websocket/listener
               (connect options uri "https://app.example.test"))))
    (is (= 403 (:status (connect options uri "http://app.example.test")))
        "a configured origin must match exactly")
    (is (= 403 (:status (connect options uri "https://evil.test"))))))

(deftest pages-do-not-check-the-origin
  (is (= 200 (:status (connect "/game-of-life" "http://evil.test")))))

(deftest sign-up-saves-a-submission
  (let [response ((server/app-handler)
                  {:request-method :post
                   :uri "/sign-up/submissions"
                   :headers {"content-type" "application/json"
                             "accept" "application/json"}
                   :body (java.io.ByteArrayInputStream.
                          (.getBytes "{\"email\":\"a@b.c\",\"plan\":\"pro\",\"topic\":[],\"newsletter\":[\"yes\"]}"))})]
    (is (= 201 (:status response)))
    (is (= "{\"message\":\"a@b.c joined the pro plan. Topics: none. Newsletter: yes.\"}"
           (slurp (:body response))))))

(defn -main []
  (let [{:keys [fail error]} (clojure.test/run-tests 'pavlov-web-example.routes-test)]
    (when (pos? (+ fail error))
      (System/exit 1))))
