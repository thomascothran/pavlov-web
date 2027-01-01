(ns pavlov-web-example-runner
  (:require [cljs.test :as test]
            [pavlov-web-example.integration.browser-only.client-test]
            [pavlov-web-example.integration.client.main-test]
            [pavlov-web-example.integration.client.runtime-test]
            [pavlov-web-example.integration.game-of-life.client-test]))

(defn main
  []
  (-> (test/run-tests
       'pavlov-web-example.integration.browser-only.client-test
       'pavlov-web-example.integration.client.main-test
       'pavlov-web-example.integration.client.runtime-test
       'pavlov-web-example.integration.game-of-life.client-test)
      js/Promise.resolve
      (.then (fn [summary]
               (js/process.exit (if (test/successful? summary) 0 1))))))

(-> (main)
    (.catch (fn [error]
              (js/console.error error)
              (set! (.-exitCode js/process) 1))))
