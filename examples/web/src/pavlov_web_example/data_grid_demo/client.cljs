(ns pavlov-web-example.data-grid-demo.client
  (:require [pavlov-web-example.client.runtime :as runtime]))

(def page-id :data-grid)

(defn init!
  ([]
   (init! {}))
  ([opts]
   (runtime/init!
    (merge {:ws-path "/data-grid/ws/"
            :heartbeat-interval-ms 20000
            :make-program runtime/make-bridged-program!
            :page-bthreads {}}
           opts))))

(defn mounted?
  []
  (= "data-grid"
     (.getAttribute (.-body js/document) "data-pavlov-page")))

(def page
  {:page-id page-id
   :mounted? mounted?
   :init! init!})
