(ns pavlov-web-data-grid.grids
  "The tables and views that the grid can show, and the columns of each.

  The server builds the query schema from this, and will draw the headings,
  filters and column picker from it too.")

;; Each key is a `:query/name`. Columns are in the order the column picker lists
;; them. A column has:
;;
;;   :name   what queries call it
;;   :label  what the user sees
;;   :type   `:text`, `:date` or `:number`. It decides which operators and
;;           aggregates the column can have.
;;   :can    what the user can do with it: `:sort`, `:filter`, `:group`,
;;           `:aggregate` and `:hide`
(def grids
  {:tasks
   {:columns
    [{:name :title, :label "Title", :type :text, :can #{:sort :filter}}
     {:name :project, :label "Project", :type :text, :can #{:sort :filter :group :hide}}
     {:name :status, :label "Status", :type :text, :can #{:sort :filter :group :hide}}
     {:name :due, :label "Due", :type :date, :can #{:sort :filter :group :aggregate :hide}}
     {:name :estimate, :label "Estimate", :type :number, :can #{:sort :filter :aggregate :hide}}]}

   :projects
   {:columns
    [{:name :name, :label "Name", :type :text, :can #{:sort :filter}}
     {:name :owner, :label "Owner", :type :text, :can #{:sort :filter :group :hide}}]}})
