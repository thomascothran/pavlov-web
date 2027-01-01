(ns pavlov-web-data-grid.model.check-test
  "The browser's and the server's bthreads together, in every order that the user and the
  database allow. There is no transport, so they see each other's events."
  (:require [clojure.test :refer [deftest is]]
            [pavlov-web-data-grid.client :as client]
            [pavlov-web-data-grid.example-data-sources :as example-data-sources]
            [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-views :as example-views]
            [pavlov-web-data-grid.model.environment.incoming :as incoming]
            [pavlov-web-data-grid.model.environment.state :as state]
            [pavlov-web-data-grid.model.progress :as progress]
            [pavlov-web-data-grid.model.safety :as safety]
            [pavlov-web-data-grid.model.scenarios :as scenarios]
            [pavlov-web-data-grid.query :as query]
            [pavlov-web-data-grid.server :as server]
            [pavlov-web-data-grid.table :as table]
            [tech.thomascothran.pavlov.model.check :as check]))

(defn make-config
  []
  (let [scenarios (scenarios/make-bthreads)]
    {:bthreads
     (merge (client/make-bthreads "my-tasks" (query/first-query example-views/tasks))
            (client/make-bthreads "all-projects" (query/first-query example-views/projects))
            (client/make-bthreads "asks-for-password"
                                  (assoc example-queries/normal
                                         :query/columns [:title :password]))
            (server/make-bthreads {:views        example-views/all
                                   :data-sources example-data-sources/all
                                   :draw         table/draw})
            scenarios
            (progress/make-bthreads))

     :environment-bthreads (merge (incoming/make-bthreads) (state/make-bthreads))
     :safety-bthreads      (safety/make-bthreads)

     ;; Each scenario has the name of the event that ends it.
     :possible             (set (keys scenarios))

     ;; The grid waits for the user forever, so it has no last event.
     :check-deadlock?      false}))

(deftest the-data-grid
  (is (nil? (check/check (make-config)))))
