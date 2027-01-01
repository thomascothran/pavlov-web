(ns pavlov-web-example.unit.client-events-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [pavlov-web-example.client-events :as client-events]))

(def parse
  (client-events/make-parser
   [:multi {:dispatch client-events/event-type}
    [:task/save
     [:map
      [:type :keyword]
      [:status [:enum :open :done]]
      [:dom/form [:map [:values [:map [:task-name :string]]]]]]]]))

(deftest both-compilers-messages-become-the-same-event
  (let [event {:type :task/save
               :status :done
               :dom/form {:values {:task-name "Buy milk"}}}]
    (doseq [message ["{:type :task/save, :status :done, :dom/form {:values {:task-name \"Buy milk\"}}, :terminal true}"
                     ;; Squint has no keywords, so it prints these values as strings.
                     "{:type \"task/save\", :status \"done\", :dom/form {:values {:task-name \"Buy milk\"}}, :terminal true}"]]
      (is (= event (parse (edn/read-string message)))))))

(deftest messages-that-do-not-match-are-dropped
  (doseq [message [{:type :task/delete}
                   {:type :task/save}
                   {:type :task/save :status :lost :dom/form {:values {:task-name "x"}}}
                   {:type :task/save :status :done :dom/form {:values {:task-name 5}}}]]
    (is (nil? (parse message)) (pr-str message))))
