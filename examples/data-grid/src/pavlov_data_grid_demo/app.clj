(ns pavlov-data-grid-demo.app
  (:require [clojure.string :as str]
            [pavlov-data-grid-demo.origin :as origin]
            [pavlov-data-grid-demo.orders :as orders]
            [pavlov-data-grid-demo.telemetry :as telemetry]
            [pavlov-data-grid.grid :as grid]
            [reitit.ring :as ring]
            [ring.adapter.jetty9 :as jetty]))

(def default-port 5081)

(defn- page-routes
  "The page at `path`, its WebSocket and its downloads. They look the page up for each
  request, so that nothing is made before it is asked for."
  [{:keys [path prefix render !page allowed-origins]}]
  [[path
    {:get (fn [_request]
            {:status 200
             :headers {"content-type" "text/html; charset=utf-8"}
             :body (render)})}]
   [(str prefix "/ws/")
    {:middleware [[origin/wrap-allowed-origin allowed-origins]]
     :get (fn [request]
            ((grid/websocket-handler @!page) request))}]
   [(str prefix "/export/:token")
    {:get (fn [request]
            ((grid/export-handler @!page) request))}]])

(defn make-handler
  "`:allowed-origins` are the other websites whose pages may open a WebSocket.
  The app's own pages always may."
  [{:keys [allowed-origins]}]
  (ring/ring-handler
   (ring/router
    [(page-routes {:path "/" :prefix "" :allowed-origins allowed-origins
                   :render telemetry/render-page :!page telemetry/page})
     (page-routes {:path "/orders" :prefix "/orders" :allowed-origins allowed-origins
                   :render orders/render-page :!page orders/page})])
   (ring/routes
    ;; Not "public", because the other example has one, and the development
    ;; server runs both from one classpath.
    (ring/create-resource-handler {:path "/" :root "pavlov_data_grid_public"})
    (ring/create-default-handler))))

(defonce ^:private !server (atom nil))

(defn stop! []
  (when-let [server @!server]
    (.stop server)
    (reset! !server nil)))

(defn start!
  "Start the server. With `:hot-reload`, each request uses the current code."
  [{:keys [port hot-reload] :as options}]
  (stop!)
  (reset! !server
          (jetty/run-jetty (if hot-reload
                             (fn [request] ((make-handler options) request))
                             (make-handler options))
                           {:port (or port default-port)
                            :join? false})))

(defn- allowed-origins
  "From a comma-separated ALLOWED_ORIGINS."
  []
  (some->> (System/getenv "ALLOWED_ORIGINS")
           (#(str/split % #","))
           (into #{} (comp (map str/trim) (remove str/blank?)))))

(defn -main
  [& [port]]
  (start! {:port (some-> (or port (System/getenv "PORT")) parse-long)
           :allowed-origins (allowed-origins)})
  @(promise))
