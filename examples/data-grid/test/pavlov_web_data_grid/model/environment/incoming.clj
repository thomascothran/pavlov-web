(ns pavlov-web-data-grid.model.environment.incoming
  "Stands in for the user, who can do any of these things at any time."
  (:require [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-sends
  "Two sends are enough to send one grid twice, or two grids at once."
  []
  (b/with-priority bp/external-priority
    (b/repeat 2 {:request #{{:type :grid/send :grid/id "my-tasks"}
                            {:type :grid/send :grid/id "all-projects"}
                            {:type :grid/send :grid/id "asks-for-password"}}})))

(defn- make-sort-clicks
  "Three clicks are enough to take one column through its whole cycle, or to add a second
  column and stop sorting by the first. They can come before, between or after the sends."
  []
  (b/with-priority bp/external-priority
    (b/repeat 3 {:request #{{:type :grid/sort-toggled :grid/id "my-tasks" :column :due}
                            {:type :grid/sort-toggled :grid/id "my-tasks" :column :title}}})))

(defn make-bthreads
  []
  {::sends       (make-sends)
   ::sort-clicks (make-sort-clicks)})
