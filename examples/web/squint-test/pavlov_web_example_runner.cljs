(ns pavlov-web-example-runner
  (:require [cljs.test :as test]
            [pavlov-web-example.browser-only.client-test]
            [pavlov-web-example.client.main-test]
            [pavlov-web-example.client.runtime-test]
            [pavlov-web-example.game-of-life.client-test]))

(defn main
  []
  (-> (test/run-tests
       'pavlov-web-example.browser-only.client-test
       'pavlov-web-example.client.main-test
       'pavlov-web-example.client.runtime-test
       'pavlov-web-example.game-of-life.client-test)
      js/Promise.resolve
      (.then (fn [summary]
               (js/process.exit (if (test/successful? summary) 0 1))))))

(-> (main)
    (.catch (fn [error]
              (js/console.error error)
              (set! (.-exitCode js/process) 1))))
