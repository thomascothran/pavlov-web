(ns pavlov-web-data-grid.model.scenarios
  "What the grid should be able to do. Each scenario only watches the events that the
  grid, the user and the database request. When it has seen the whole story, it requests a
  completion event, so the model check can prove that the story is possible.

  None of these are environment bthreads. Those are in `model.environment`, and they send
  the user's clicks and the results of queries.

  Each bthread has the same name as its completion event."
  (:require [pavlov-web-data-grid.example-queries :as example-queries]
            [pavlov-web-data-grid.example-views :as example-views]
            [tech.thomascothran.pavlov.bthread :as b]))

(defn- make-first-load
  "The page opens, and the tasks appear."
  []
  (b/scenario
   [{:wait-where {:grid/send {:grid/id "my-tasks"}}}
    {:wait-where {:grid/query-submitted {:grid/id    "my-tasks"
                                         :request-id 1
                                         :query      example-queries/normal}}}
    {:wait-where {:grid/run-query! {:grid/id    "my-tasks"
                                    :request-id 1
                                    :view       example-views/tasks
                                    :query      example-queries/normal}}}
    {:wait-where {:grid/query-succeeded {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::first-load-completed}}}]))

(defn- make-two-grids-on-one-page
  "Both grids are on request 1. The second one is answered first."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/query-submitted {:grid/id "all-projects" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "all-projects" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#all-projects .rows"]]}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::two-grids-on-one-page-completed}}}]))

(defn- make-old-answer-comes-first
  "The user sends again before the first answer arrives."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:request #{{:type ::old-answer-comes-first-completed}}}]))

(defn- make-old-answer-comes-last
  "The first query is so slow that the second one is answered before it."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 2}}}
    {:wait-where {:pavlov.web.dom/ops [:at [:ops 0 :selector] [:= "#my-tasks .rows"]]}}
    {:wait-where {:grid/drawn {:grid/id "my-tasks" :request-id 1}}}
    {:request #{{:type ::old-answer-comes-last-completed}}}]))

(defn- make-query-rejected
  "The query asks for a column that the view does not have."
  []
  (b/scenario
   [{:wait-where {:grid/query-submitted {:grid/id "asks-for-password"}}}
    {:wait-where {:grid/query-rejected
                  {:grid/id    "asks-for-password"
                   :request-id 1
                   :problems   [{:problem :unknown-column :column :password}]}}}
    {:request #{{:type ::query-rejected-completed}}}]))

(defn make-bthreads
  []
  {::first-load-completed             (make-first-load)
   ::two-grids-on-one-page-completed  (make-two-grids-on-one-page)
   ::old-answer-comes-first-completed (make-old-answer-comes-first)
   ::old-answer-comes-last-completed  (make-old-answer-comes-last)
   ::query-rejected-completed         (make-query-rejected)})
