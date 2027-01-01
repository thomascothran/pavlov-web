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

(def ^:private filters
  "Two filters for one column, so the second can replace the first, and one for another."
  #{{:type    :grid/filter-set
     :grid/id "my-tasks"
     :column  :status
     :filter  [:any-of [:= "open"]]}
    {:type    :grid/filter-set
     :grid/id "my-tasks"
     :column  :status
     :filter  [:any-of [:= "blocked"]]}
    {:type    :grid/filter-set
     :grid/id "my-tasks"
     :column  :due
     :filter  [:all-of [:>= "2027-01-01"] [:< "2027-02-01"]]}})

(def ^:private clears
  #{{:type :grid/filter-cleared :grid/id "my-tasks" :column :status}
    {:type :grid/all-filters-cleared :grid/id "my-tasks"}})

(def ^:private pages
  #{{:type :grid/page-selected :grid/id "my-tasks" :page 3}})

(defn- make-clicks
  "Two changes, such as a new page and then a sort, and a third that undoes something.
  They can come before, between or after the sends.

  Each click offers only what some scenario needs there: nothing can be cleared on the
  first, and only sorting and clearing need a third. Offering everything three times would
  make the number of states grow with the cube of the number of changes."
  []
  (b/with-priority bp/external-priority
    (b/scenario
     [{:request (into #{} cat [sorts filters pages])}
      {:request (into #{} cat [sorts filters pages])}
      {:request (into #{} cat [sorts clears])}])))

(defn make-bthreads
  []
  {::sends  (make-sends)
   ::clicks (make-clicks)})
