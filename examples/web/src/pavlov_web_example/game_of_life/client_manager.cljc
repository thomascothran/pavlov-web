(ns pavlov-web-example.game-of-life.client-manager
  "Bring a new client up to date: first the status, then the board."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-get-status-for-new-client-bthread
  []
  (b/scenario
   [{:wait-on #{:game-of-life/client-opened}}
    (fn [{:keys [event]}]
      {:bid {:request #{{:type :game-of-life/get-status-snapshot
                         :client-id (:client-id event)}}}
       :next-step :first})]))

(defn- make-get-board-after-status-bthread
  []
  (b/scenario
   [{:wait-on #{:game-of-life/status-snapshot}}
    (fn [{:keys [event]}]
      {:bid {:request #{{:type :game-of-life/get-board-snapshot
                         :client-id (:client-id event)}}}
       :next-step :first})]))

(defn make-bthreads
  []
  {:get-status-for-new-client (make-get-status-for-new-client-bthread)
   :get-board-after-status (make-get-board-after-status-bthread)})
