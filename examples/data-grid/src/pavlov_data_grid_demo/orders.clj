(ns pavlov-data-grid-demo.orders
  "Two linked grids: the lines are those of the orders that are selected."
  (:require [pavlov-data-grid-demo.data :as data]
            [pavlov-data-grid-demo.layout :as layout]
            [pavlov-data-grid.grid :as grid]
            [pavlov-data-grid.view :as view]
            [tech.thomascothran.pavlov.bthread :as b]))

;; Configs, which are plain data

(def orders
  {:label "Orders"
   :source {:sql ["select o.id, o.placed_on, o.status, o.total,
                          c.name as customer, c.country
                   from orders o
                   join customers c on c.id = o.customer_id"]}
   :row-key [:id]
   :sort [[:placed :desc] [:order :desc]]
   :page-size 10
   :page-sizes [10 25 50]
   :selection {:max 100}
   :export {:max-rows 100000}
   :columns
   [{:id :order :column :id :label "Order" :class "is-main is-id" :format "0"
     :sort? true :filter #{:= :between}}
    {:id :customer :label "Customer" :sort? true :group? true
     :filter #{:contains :not-contains :=}}
    {:id :country :label "Country" :sort? true :group? true
     :filter #{:in :not-in} :options data/countries}
    {:id :status :label "Status" :sort? true :group? true
     :filter #{:in :not-in} :options data/order-statuses}
    {:id :placed :column :placed_on :label "Placed" :format "d MMM yyyy"
     :sort? true :filter #{:between :> :<}}
    {:id :total :label "Total" :format "$#,##0.00" :aggregates [:sum :avg]
     :sort? true :filter #{:between :> :<}}]})

(def order-lines
  {:label "Order lines"
   ;; A view of the database.
   :source {:table :order_details}
   :row-key [:order_id :line_no]
   :sort [[:order :desc] [:line :asc]]
   :page-size 10
   :page-sizes [10 25 50]
   :selection {:max 1000}
   :export {:max-rows 100000}
   :columns
   [{:id :order :column :order_id :label "Order" :class "is-id" :format "0"
     :sort? true :group? true}
    {:id :line :column :line_no :label "Line" :sort? true}
    {:id :product :label "Product" :class "is-main" :sort? true :group? true
     :filter #{:contains :not-contains}}
    {:id :category :label "Category" :sort? true :group? true
     :filter #{:in :not-in} :options data/categories}
    {:id :quantity :label "Quantity" :aggregates [:sum] :sort? true :filter #{:> :< :=}}
    {:id :unit-price :column :unit_price :label "Unit price" :format "$#,##0.00"
     :sort? true :filter #{:between :> :<}}
    {:id :amount :label "Amount" :format "$#,##0.00" :aggregates [:sum]
     :sort? true :filter #{:between :> :<}}]})

(defn- status-cell
  [{:keys [text]}]
  [:span {:class ["status" (str "is-" text)]} text])

;; The link between the grids. Neither knows of the other.

(defn- make-lines-bthread
  "Show the lines of the selected orders, and none to begin with."
  []
  (b/step
   (fn [_state {:keys [type row-keys]}]
     [nil (cond-> {:wait-where {:data-grid/selection-changed {:grid/id :orders}}}
            ;; Our own request, which is done.
            (not= :data-grid/condition-set type)
            (assoc :request
                   #{{:type :data-grid/condition-set
                      :grid/id :order-lines
                      :id :order
                      :value (if (seq row-keys)
                               [:in :order_id (mapv :id row-keys)]
                               :none)}}))])))

(defn- make-empty-text-bthread
  "Without an order there are no lines, and the grid should say what to do about it."
  []
  (b/step
   (fn [_state {:keys [type row-keys]}]
     [nil (cond-> {:wait-where {:data-grid/selection-changed {:grid/id :orders}}}
            (not= :data-grid/empty-text-set type)
            (assoc :request
                   #{{:type :data-grid/empty-text-set
                      :grid/id :order-lines
                      :text (when (empty? row-keys)
                              "Select an order to see its lines")}}))])))

(defn- chip-ops
  [row-keys]
  [(layout/set-property ".chip" "textContent"
                        (if (= 1 (count row-keys))
                          (str "Order " (:id (first row-keys)))
                          (str (count row-keys) " orders")))
   (layout/set-property ".chip" "hidden" (empty? row-keys))])

(defn- make-chip-bthread
  "Say whose lines they are. A new connection has no selection, but the page may still show
  that of the last."
  []
  (b/scenario
   [{:wait-on #{:pavlov.web.server/connected}
     :wait-where {:data-grid/selection-changed {:grid/id :orders}}}
    (fn [{{:keys [row-keys]} :event}]
      {:bid {:request #{(view/send-ops (chip-ops row-keys))}}
       :next-step :first})]))

(def page
  "The page. The first use creates the data."
  (delay
    (let [options {:datasource @data/datasource}]
      (grid/make-page
       {:grids {:orders (grid/make-grid orders
                                        (assoc options :cells {:status {:render status-cell}}))
                :order-lines (grid/make-grid order-lines options)}
        :client-events layout/client-events
        :export-path "/orders/export/"
        :bthreads (fn [_request]
                    {:demo/theme (layout/make-theme-bthread)
                     :demo/lines (make-lines-bthread)
                     :demo/empty-text (make-empty-text-bthread)
                     :demo/chip (make-chip-bthread)})}))))

(defn render-page
  []
  (layout/render
   {:heading "Orders"
    :path "/orders"
    :ws-path "/orders/ws/"
    :theme "paper"
    :intro (str "A hundred thousand made-up orders, from a query with a join. Check one or more"
                " to see their lines below, which come from a view of the database. The two grids"
                " do not know each other: a few lines of the page's own code link them.")}
   [:div {:class "section-heading"}
    [:h2 "All orders"]]
   (grid/shell @page :orders)
   [:div {:class "section-heading"}
    [:h2 "Lines"]
    ;; An event that the grid has anyway, for its own button.
    [:button (merge {:class "chip" :type "button" :hidden true}
                    (grid/send-on :click {:type :data-grid/selection-cleared
                                          :grid/id :orders}))]]
   (grid/shell @page :order-lines)))
