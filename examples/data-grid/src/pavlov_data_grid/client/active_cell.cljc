(ns pavlov-data-grid.client.active-cell
  "Where the keyboard is in each grid.

  Only the browser can do this: a key must move the focus at once, and a new page of rows
  takes the cell away that had it. `pavlov-data-grid.client.active-cell-events` reads the
  page and moves the focus. This decides where to.

  A place is a row, counted from 0 at the headings among all rows that show, and a column.
  A row for a group has fewer cells than there are columns. This remembers which column
  the user came from, so that they get back to it in the next row that has it."
  (:require [tech.thomascothran.pavlov.bthread :as b]))

(defn- index-of [items item]
  (count (take-while #(not= item %) items)))

(defn- beside
  "The item so many places from another, or the last one on that side."
  [items item by]
  (nth items (-> (+ by (index-of items item))
                 (max 0)
                 (min (dec (count items))))))

(defn- destination
  "Where a key leads, as `{:row :column}`, or nil if it does not move the active cell.
  `wanted` is the column that the user came from.

  The event has the place that the active cell has now, the number of `:rows`, the
  `:columns` from left to right, and `:stops`, those that have a cell in this row."
  [{:keys [key control? row rows column columns stops]} wanted]
  (case key
    "ArrowUp" {:row (max 0 (dec row)) :column wanted}
    "ArrowDown" {:row (min (dec rows) (inc row)) :column wanted}
    "ArrowLeft" {:row row :column (beside stops column -1)}
    "ArrowRight" {:row row :column (beside stops column 1)}
    "Home" (if control?
             {:row 0 :column (first columns)}
             {:row row :column (first stops)})
    "End" (if control?
            {:row (dec rows) :column (last columns)}
            {:row row :column (last stops)})
    ;; Out of the control that is being used, and back to its cell.
    "Escape" {:row row :column column}
    nil))

(defn- after-key
  "Return the state of the grid, and what to request."
  [{:keys [wanted] :as state}
   {:keys [key column columns pavlov-send in-rows? shift?] :as event}]
  (let [grid-id (:grid/id event)
        wanted (if (some #(= wanted %) columns) wanted column)
        place (destination event wanted)]
    (cond
      place
      [(assoc state :wanted (:column place))
       (assoc place
              :type :data-grid.client/cell-requested
              :grid/id grid-id
              :focus? true)]

      (= "Enter" key)
      [state {:type :data-grid.client/cell-entered :grid/id grid-id}]

      ;; Select the row, as its checkbox does.
      (= " " key)
      [state (when pavlov-send
               {:type :data-grid.client/message
                :pavlov-send pavlov-send
                :data-grid.client/shift? shift?})]

      ;; A key for another page does what its button does. There may be no such page.
      pavlov-send
      [(assoc state :wanted wanted :paging? in-rows?)
       {:type :data-grid.client/message :pavlov-send pavlov-send}]

      :else [state nil])))

(defn- after-replacement
  "The active cell is gone. `:places` has the rows that are now in the list that it was in,
  and `:row` is where it was among them. Go to the same place, or to the start of another
  page. Without rows, go to the headings."
  [{:keys [wanted paging?] :as state} {:keys [places row column focus?] :as event}]
  [(assoc state :paging? false)
   {:type :data-grid.client/cell-requested
    :grid/id (:grid/id event)
    :row (cond
           (empty? places) 0
           paging? (first places)
           :else (nth places (min row (dec (count places)))))
    :column (or wanted column)
    :focus? focus?}])

(defn make-active-cell-bthread
  "Its state has for each grid the `:wanted` column, and whether the user is `:paging?`
  with the keyboard, from within the rows."
  []
  (b/step
   (fn [grids event]
     (let [grid-id (:grid/id event)
           state (get grids grid-id {})
           [state request]
           (case (:type event)
             :data-grid.client/key-pressed (after-key state event)
             :data-grid.client/cells-replaced (after-replacement state event)
             ;; By the user, with the pointer or the Tab key.
             :data-grid.client/cell-focused [{} nil]
             [state nil])]
       [(if grid-id (assoc (or grids {}) grid-id state) (or grids {}))
        (cond-> {:wait-on #{:data-grid.client/key-pressed
                            :data-grid.client/cells-replaced
                            :data-grid.client/cell-focused}}
          request (assoc :request #{request}))]))))
