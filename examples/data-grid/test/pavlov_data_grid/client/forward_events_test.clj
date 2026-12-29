(ns pavlov-data-grid.client.forward-events-test
  (:require [clojure.test :refer [deftest is]]
            [pavlov-data-grid.client.forward-events :as forward-events]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.web.server :as server]))

(deftest each-event-is-sent-once-or-dropped
  (let [!sent (atom [])
        program (bp/make-program!
                 {:forward-events (forward-events/make-forward-events-bthread)
                  :bridge (server/make-server-bridge-bthread
                           (constantly nil)
                           {:encode identity :send! #(swap! !sent conj %)})})
        submit! #(bp/submit-event! program %)
        click (fn [text] {:type :data-grid.client/message :pavlov-send text :alt? true})]
    (with-redefs [*err* (java.io.StringWriter.)]
      (submit! (click "before"))
      (submit! {:type :pavlov.web.server/connected})
      (submit! (click "a"))
      (submit! (click "a"))
      (submit! (assoc (click "b") :dom/input {:value "7" :name "x"}))
      (submit! (assoc (click "d")
                      :data-grid.client/shift? true
                      :data-grid.client/dropped {:column "region"}))
      (submit! {:type :pavlov.web.server/disconnected})
      (submit! (click "offline"))
      (submit! {:type :pavlov.web.server/connected})
      (submit! (click "c"))
      @(bp/stop! program))
    (is (= [["a" nil] ["a" nil] ["b" "7"] ["d" nil] ["c" nil]]
           (map (juxt :event :value) @!sent)))
    (is (= [nil nil nil true nil] (map :shift? @!sent)))
    (is (= [nil nil nil {:column "region"} nil] (map :dropped @!sent)))
    (is (= #{#{:type :event :value :shift? :dropped}} (set (map (comp set keys) @!sent))))))
