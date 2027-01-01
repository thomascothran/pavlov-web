(ns pavlov-web-data-grid.model.environment.incoming
  "Stands in for the user, who can do any of these things at any time."
  (:require [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-user
  "The user acts twice. That is enough to send one grid twice, or two grids at once."
  []
  (b/with-priority bp/external-priority
    (b/repeat 2 {:request #{{:type :grid/send :grid/id "my-tasks"}
                            {:type :grid/send :grid/id "all-projects"}
                            {:type :grid/send :grid/id "asks-for-password"}}})))

(defn make-bthreads
  []
  {::user (make-user)})
