(ns pavlov-data-grid.client.resize-events
  "Tell a program what the user does to a column's width, for the `resize-column` bthread.

  The markup has `pavlov-resize`, with a column, on the edge of a heading. A button for the
  same column has `pavlov-resize-by`, with a number of pixels, or `pavlov-resize-reset`.")

(defn- grid-of [element]
  (.closest element "[data-grid-id]"))

(defn- columns-up-to
  "The visible columns up to `column`, from left to right, with their widths."
  [grid column]
  (let [headings (->> (js/Array.from (.querySelectorAll grid ".data-grid__heading"))
                      (filter #(.checkVisibility %))
                      (mapv (fn [heading]
                              (let [rect (.getBoundingClientRect heading)]
                                {:column (.getAttribute heading "data-column")
                                 :left (.-left rect)
                                 :width (.-width rect)})))
                      (sort-by :left))
        own (first (filter #(= column (:column %)) headings))]
    (filterv #(<= (:left %) (:left own)) headings)))

(defn- press-event
  [element column x]
  (let [grid (grid-of element)]
    {:type :data-grid.client/edge-pressed
     :grid/id (.getAttribute grid "data-grid-id")
     :column column
     :columns (columns-up-to grid column)
     :x x}))

(defn- reset-event
  [element column]
  {:type :data-grid.client/width-reset
   :grid/id (.getAttribute (grid-of element) "data-grid-id")
   :column column})

(defn attach!
  "Submit what the user does. Return a function that stops listening."
  [submit!]
  (let [!pressed? (atom false)
        end! (fn [event]
               (when @!pressed?
                 (reset! !pressed? false)
                 (submit! event)))
        cancel! #(end! {:type :data-grid.client/edge-cancelled})
        edge-of (fn [native-event]
                  (.closest (.-target native-event) "[pavlov-resize]"))
        listeners
        {"pointerdown" (fn [native-event]
                         (cancel!)
                         (when-let [edge (edge-of native-event)]
                           (when (zero? (.-button native-event))
                             (reset! !pressed? true)
                             (submit! (press-event edge (.getAttribute edge "pavlov-resize")
                                                   (.-clientX native-event))))))
         "pointermove" (fn [native-event]
                         (cond
                           (not @!pressed?) nil
                           (zero? (.-buttons native-event)) (cancel!)
                           :else (submit! {:type :data-grid.client/edge-moved
                                           :x (.-clientX native-event)})))
         "pointerup" #(end! {:type :data-grid.client/edge-released})
         "pointercancel" cancel!
         "keydown" (fn [native-event]
                     (when (= "Escape" (.-key native-event))
                       (cancel!)))
         "dblclick" (fn [native-event]
                      (when-let [edge (edge-of native-event)]
                        (submit! (reset-event edge (.getAttribute edge "pavlov-resize")))))
         ;; The menu does what a drag of so many pixels would.
         "click" (fn [native-event]
                   (when-let [button (.closest (.-target native-event)
                                               "[pavlov-resize-by], [pavlov-resize-reset]")]
                     (let [column (.getAttribute button "data-column")]
                       (if (.hasAttribute button "pavlov-resize-reset")
                         (submit! (reset-event button column))
                         (do
                           (submit! (press-event button column 0))
                           (submit! {:type :data-grid.client/edge-moved
                                     :x (js/Number (.getAttribute button "pavlov-resize-by"))})
                           (submit! {:type :data-grid.client/edge-released}))))))}]
    (doseq [[event-name listener] listeners]
      (.addEventListener js/document event-name listener))
    (fn []
      (doseq [[event-name listener] listeners]
        (.removeEventListener js/document event-name listener)))))
