(ns pavlov-data-grid.client.copy-rows-test
  (:require [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.copy-rows :as copy-rows]
            [tech.thomascothran.pavlov.bprogram :as bp]))

(defn- run
  "What the bthreads request after some events."
  [& events]
  (let [!seen (atom [])
        program (bp/make-program!
                 {:copy-rows (copy-rows/make-copy-rows-bthread)
                  :copy-status (copy-rows/make-copy-status-bthread)}
                 {:subscribers
                  {:seen (fn [{:keys [type event text ops]} _program]
                           (case type
                             :data-grid.client/copy-started (swap! !seen conj :started)
                             :pavlov.web.server/send-event
                             (swap! !seen conj [:asked (:grid/id event)])
                             :data-grid.client/copy-loaded (swap! !seen conj [:loaded text])
                             :pavlov.web.dom/ops
                             (doseq [{:keys [selector value]} ops]
                               (swap! !seen conj [(second (re-find #"id=\"(.)\"" selector))
                                                  value]))
                             nil))}})]
    (doseq [event events]
      (bp/submit-event! program event))
    @(bp/stop! program)
    @!seen))

(def ^:private copy {:type :data-grid.client/copy-requested :pavlov-grid "a"})
(defn- answered [grid-id row-count text]
  {:type :data-grid.client/copy-answered :grid/id grid-id :count row-count :text text})
(defn- finished [written?]
  {:type :data-grid.client/copy-finished :written? written?})
(def ^:private long-ago {:type :data-grid.client/copied-long-ago})

(deftest the-rows-come-from-the-server
  (is (= [:started [:asked "a"] [:loaded "x"] ["a" "Copied 2 rows"] ["a" ""]]
         (run copy (answered "b" 9 "other") (answered "a" 2 "x") (finished true) long-ago)))
  (is (= ["a" "Copied 1 row"] (last (run copy (answered "a" 1 "x") (finished true))))))

(deftest it-says-when-nothing-was-copied
  (is (= [[:loaded nil] ["a" "Could not load the rows to copy"]]
         (drop 2 (run copy (answered "a" 0 nil) (finished false)))))
  (is (= ["a" "The browser did not allow the copy"]
         (last (run copy (answered "a" 1 "x") (finished false)))))
  (testing "also if the connection is lost meanwhile"
    (is (= [[:loaded nil] ["a" "Could not load the rows to copy"]]
           (drop 2 (run copy {:type :pavlov.web.server/disconnected} (finished false)))))))

(deftest copies-do-not-overlap
  (is (= [:started [:asked "a"] [:loaded "x"] ["a" "Copied 1 row"]
          :started [:asked "a"]]
         (run copy copy (answered "a" 1 "x") (finished true) copy))))

(deftest one-message-shows-at-a-time
  (let [copied (fn [grid-id] {:type :data-grid.client/copied :grid/id grid-id
                              :message "Copied the cell"})]
    (is (= [["a" "Copied the cell"] ["b" "Copied the cell"] ["a" ""] ["b" ""]]
           (run (copied "a") (copied "b") long-ago long-ago)))))
