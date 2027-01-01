(ns pavlov-web-data-grid.model.environment.incoming
  "Stands in for the user, who can do any of these things at any time."
  (:require [tech.thomascothran.pavlov.bprogram :as bp]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-sends
  "Two sends are enough to send one grid twice, or two grids at once. The
  rules about old answers in `model.safety` also count on there being no third."
  []
  (b/with-priority bp/external-priority
    (b/repeat 2 {:request #{{:type :grid/send :grid/id "my-tasks"}
                            {:type :grid/send :grid/id "all-projects"}
                            {:type :grid/send :grid/id "asks-for-password"}}})))

(def ^:private sorts
  #{{:type :grid/sort-toggled :grid/id "my-tasks" :column :due}
    {:type :grid/sort-toggled :grid/id "my-tasks" :column :title}})

(def ^:private changes
  "Everything the user can change."
  (into sorts
        #{{:type :grid/page-selected :grid/id "my-tasks" :page 3}}))

(defn- make-clicks
  "Two changes of any kind, such as a new page and then a sort. They can come before,
  between or after the sends.

  Only sorting needs a third, to add a column and stop sorting by the first. Three of any
  kind would make the number of states grow with the cube of the number of changes."
  []
  (b/with-priority bp/external-priority
    (b/scenario
     [{:request changes}
      {:request changes}
      {:request sorts}])))

(defn make-bthreads
  []
  {::sends  (make-sends)
   ::clicks (make-clicks)})
