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

(defn- make-clicks
  "The user sorts and changes page. Three clicks are enough to add a second column and
  stop sorting by the first, or to change page and then sort. They can come before, between or after the sends."
  []
  (b/with-priority bp/external-priority
    (b/repeat 3 {:request #{{:type :grid/sort-toggled :grid/id "my-tasks" :column :due}
                            {:type :grid/sort-toggled :grid/id "my-tasks" :column :title}
                            {:type :grid/page-selected :grid/id "my-tasks" :page 3}}})))

(defn make-bthreads
  []
  {::sends  (make-sends)
   ::clicks (make-clicks)})
