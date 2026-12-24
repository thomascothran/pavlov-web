(ns pavlov-web-runner
  (:require [cljs.test :as test]
            [tech.thomascothran.pavlov.web.client.websocket-connection-test]
            [tech.thomascothran.pavlov.web.dom.scheduler-test]
            [tech.thomascothran.pavlov.web.dom-test]
            [tech.thomascothran.pavlov.web.fetch-test]
            [tech.thomascothran.pavlov.web.server-test]
            [tech.thomascothran.pavlov.web.server.websocket-test]))

(defn main
  []
  (js/console.log "Pavlov Web Squint compatibility profile: experimental")
  (-> (test/run-tests
       'tech.thomascothran.pavlov.web.client.websocket-connection-test
       'tech.thomascothran.pavlov.web.dom.scheduler-test
       'tech.thomascothran.pavlov.web.dom-test
       'tech.thomascothran.pavlov.web.fetch-test
       'tech.thomascothran.pavlov.web.server-test
       'tech.thomascothran.pavlov.web.server.websocket-test)
      js/Promise.resolve
      (.then (fn [summary]
               (js/process.exit (if (test/successful? summary) 0 1))))))

(-> (main)
    (.catch (fn [error]
              (js/console.error error)
              (set! (.-exitCode js/process) 1))))
