(ns pavlov-data-grid.client.resume-test
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.address :as address]
            [pavlov-data-grid.client.resume :as resume]
            [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.web.server :as server]))

(def ^:private connected {:type :pavlov.web.server/connected})
(def ^:private disconnected {:type :pavlov.web.server/disconnected})

(defn- confirmed [grid-id params]
  {:type :data-grid.client/view-confirmed :grid/id grid-id :params params})

(defn- run
  "Return what the browser sends, and the addresses that it asks for."
  [events]
  (let [!sent (atom [])
        !addresses (atom [])
        grid-ids ["a" "b"]
        views {"a" [["page" "2"]]}
        program (bp/make-program!
                 {:resume (resume/make-resume-bthread grid-ids views)
                  :address (address/make-address-bthread grid-ids views)
                  :bridge (server/make-server-bridge-bthread
                           (constantly nil)
                           {:encode identity :send! #(swap! !sent conj %)})}
                 {:subscribers
                  {:addresses (fn [event _program]
                                (when (= :data-grid.client/address-changed (:type event))
                                  (swap! !addresses conj (:fragment event))))}})]
    (doseq [event events]
      (bp/submit-event! program event))
    @(bp/stop! program)
    {:sent (map (juxt :grid/id :params) @!sent)
     :addresses @!addresses}))

(deftest each-connection-begins-with-the-latest-views
  (is (= [["a" [["page" "2"]]] ["b" []]]
         (:sent (run [connected]))))
  (testing "which the server confirmed, also while others wait to be sent"
    (let [{:keys [sent addresses]} (run [connected
                                         (confirmed "a" [["page" "3"]])
                                         (confirmed "b" [["sort" "x.asc"]])
                                         disconnected
                                         connected])]
      (is (= [["a" [["page" "3"]]] ["b" [["sort" "x.asc"]]]] (drop 2 sent)))
      (is (= ["a.page=3" "a.page=3&b.sort=x.asc"] addresses)))))

(deftest a-new-address-replaces-every-view
  (let [opened {:type :data-grid.client/address-opened
                :views {"a" [] "b" [["page" "9"]]}}]
    (is (= [["a" []] ["b" [["page" "9"]]]]
           (drop 2 (:sent (run [connected opened])))))
    (testing "also while offline"
      (is (= [["a" []] ["b" [["page" "9"]]]] (:sent (run [opened connected])))))))
