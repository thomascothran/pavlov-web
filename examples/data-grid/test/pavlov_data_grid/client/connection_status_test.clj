(ns pavlov-data-grid.client.connection-status-test
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.connection-status :as connection-status]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(def ^:private connected {:type :pavlov.web.server/connected})
(def ^:private disconnected {:type :pavlov.web.server/disconnected})
(def ^:private lasted {:type :data-grid.client/outage-lasted})

(defn- steps
  "What the page is told, in order: the announcements, `[:inert value]` and
  `[state text]`."
  [events]
  (let [!steps (atom [])
        program (bp/make-program!
                 {:status (connection-status/make-connection-status-bthread)}
                 {:subscribers
                  {:steps
                   (fn [{:keys [type ops]} _program]
                     (case type
                       :data-grid.client/grids-stopped (swap! !steps conj :stopped)
                       :data-grid.client/grids-resumed (swap! !steps conj :resumed)
                       :pavlov.web.dom/ops
                       (doseq [{:keys [member value args]} ops]
                         (swap! !steps conj
                                (case member
                                  "inert" [:inert value]
                                  "setAttribute" (second args)
                                  "textContent" value)))
                       nil))}})]
    (doseq [event events]
      (bp/submit-event! program event))
    @(bp/stop! program)
    @!steps))

(def ^:private opening [:stopped [:inert true]])
(def ^:private opened [[:inert false] "open" "" :resumed])

(deftest the-grids-are-off-until-the-first-connection
  (is (= opening (steps [])))
  (is (= (concat opening opened) (steps [connected])))
  (testing "and say so if it takes long"
    (is (= (concat opening ["lost" "Connecting…"] opened)
           (steps [lasted connected])))))

(deftest a-short-drop-only-stops-the-grids
  (is (= (concat opening opened opening opened)
         (steps [connected disconnected connected]))))

(deftest a-long-one-has-a-message
  (is (= (concat opening opened opening ["lost" "Connection lost. Reconnecting…"] opened)
         (steps [connected disconnected lasted connected])))
  (testing "which attempts that fail do not repeat"
    (is (= (concat opening opened opening ["lost" "Connection lost. Reconnecting…"] opened)
           (steps [connected disconnected disconnected lasted disconnected disconnected
                   connected]))))
  (testing "and each outage has its own"
    (is (= (concat opening opened
                   opening ["lost" "Connection lost. Reconnecting…"] opened
                   opening ["lost" "Connection lost. Reconnecting…"])
           (steps [connected disconnected lasted connected disconnected lasted])))))

(deftest a-clock-that-is-late-changes-nothing
  (is (= (concat opening opened) (steps [connected lasted]))))
