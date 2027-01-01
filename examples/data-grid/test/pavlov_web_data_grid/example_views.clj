(ns pavlov-web-data-grid.example-views
  "Example views, for use in tests and as documentation.

  A view describes one grid: where its rows come from, and what the user can do with
  each column. It never changes while someone uses the grid. What the user has chosen
  is in the query, which starts as a copy of the view's defaults.")

(def tasks
  {;; `:query/name` picks the view.
   :view/name        :tasks
   ;; The data source says what each type of column can do.
   :view/data-source :tasks-db
   ;; Where the rows come from. Only the backend reads this, so each backend decides
   ;; what goes here.
   :view/source      {:sql "SELECT t.title, t.status, t.due, t.estimate, p.name AS project
                            FROM tasks t JOIN projects p ON p.id = t.project_id"}
   ;; Every column, in the order they are shown at first.
   ;;
   ;;   :name     what queries call it
   ;;   :label    what the user sees
   ;;   :type     one of the data source's types
   ;;   :visible  `:always`    it cannot be hidden
   ;;             `:default`   it is shown at first, and can be hidden
   ;;             `:optional`  it is hidden until the user adds it
   ;;   :can      what the user can do with it
   :view/columns
   [{:name :title :label "Title" :type :text
     :visible :always :can #{:sort :filter}}
    {:name :project :label "Project" :type :text
     :visible :default :can #{:sort :filter :group}}
    {:name :status :label "Status" :type :text
     :visible :default :can #{:sort :filter :group}}
    {:name :due :label "Due" :type :date
     :visible :default :can #{:sort :filter :group :aggregate}}
    {:name :estimate :label "Estimate" :type :number
     :visible :optional :can #{:sort :filter :aggregate}}]
   ;; The sort when the user first opens the grid.
   :view/default-sort [{:column :due :direction :asc}]
   ;; The page size at first, and the largest the user can choose.
   :view/page-size    {:default 25 :max 100}})

;; Another view of the same database, so it has the same data source.
(def projects
  {:view/name         :projects
   :view/data-source  :tasks-db
   :view/source       {:sql "SELECT name, owner FROM projects"}
   :view/columns
   [{:name :name :label "Name" :type :text
     :visible :always :can #{:sort :filter}}
    {:name :owner :label "Owner" :type :text
     :visible :default :can #{:sort :filter :group}}]
   :view/default-sort [{:column :name :direction :asc}]
   :view/page-size    {:default 25 :max 100}})

;; The tasks again, but from Elasticsearch. The title is `:text`, which Elasticsearch
;; can search but not sort, so `:can` leaves out `:sort`.
(def task-search
  {:view/name         :task-search
   :view/data-source  :task-search
   :view/source       {:index "tasks"}
   :view/columns
   [{:name :title :label "Title" :type :text
     :visible :always :can #{:filter}}
    {:name :status :label "Status" :type :keyword
     :visible :default :can #{:sort :filter :group}}
    {:name :due :label "Due" :type :date
     :visible :default :can #{:sort :filter :aggregate}}]
   :view/default-sort []
   :view/page-size    {:default 25 :max 50}})

;; Every example, by name.
(def all
  {:tasks       tasks
   :projects    projects
   :task-search task-search})
