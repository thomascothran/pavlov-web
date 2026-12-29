(ns pavlov-data-grid.client.drag-events
  "Tell a program what the pointer does, for the `drag-column` bthread. This only reads the
  page. The bthread decides what a drag does."
  (:require [pavlov-data-grid.client.drag-column :as drag-column]))

(defn- grid-id [element]
  (some-> (.closest element "[data-grid-id]")
          (.getAttribute "data-grid-id")))

(defn- edges [element]
  (let [rect (.getBoundingClientRect element)]
    {:left (.-left rect) :top (.-top rect) :right (.-right rect) :bottom (.-bottom rect)}))

(defn- items-of
  "The columns that are in a place, as the user sees them. That can be another order than
  in the page's markup."
  [element]
  (->> (js/Array.from (.querySelectorAll element "[pavlov-drag]"))
       (filter #(.checkVisibility %))
       (mapv #(assoc (edges %) :column (.getAttribute % "pavlov-drag")))
       (sort (fn [a b]
               (if (= (:top a) (:top b))
                 (- (:left a) (:left b))
                 (- (:top a) (:top b)))))
       vec))

(defn- zone-at
  "The place under the pointer that takes columns, and the columns that are in it."
  [x y]
  (when-let [element (some-> (.elementFromPoint js/document x y)
                             (.closest "[pavlov-accepts]"))]
    (assoc (edges element)
           :grid/id (grid-id element)
           :accepts (.getAttribute element "pavlov-accepts")
           :pavlov-send (.getAttribute element "pavlov-send")
           :items (items-of element))))

(defn- pointer-event [event-type native-event]
  (let [x (.-clientX native-event)
        y (.-clientY native-event)]
    {:type event-type :x x :y y :zone (zone-at x y)}))

(defn- press-event
  "The press on something that can be dragged, or nil. On a touch screen a drag scrolls
  the page, so a finger does not drag a column."
  [native-event]
  (let [element (.closest (.-target native-event)
                          ;; What is on a heading, but does not drag it.
                          "[pavlov-drag], [pavlov-resize], [popover]")]
    (when (and element
               (.hasAttribute element "pavlov-drag")
               (zero? (.-button native-event))
               (not= "touch" (.-pointerType native-event)))
      {:type :data-grid.client/pointer-pressed
       :x (.-clientX native-event)
       :y (.-clientY native-event)
       :grid/id (grid-id element)
       :column (.getAttribute element "pavlov-drag")
       :label (.getAttribute element "pavlov-drag-label")})))

(defn- drop-next-click!
  "A browser makes a click of a press and a release on the same element, also if there was
  a drag between them. It comes at once, or not at all."
  []
  (let [drop-click! (fn [native-event]
                      (.preventDefault native-event)
                      (.stopPropagation native-event))]
    (.addEventListener js/window "click" drop-click! true)
    (js/setTimeout #(.removeEventListener js/window "click" drop-click! true) 0)))

(defn attach!
  "Submit what happens between a press on something that can be dragged and its release.
  Return a function that stops listening."
  [submit!]
  (let [!press (atom nil)
        ;; Kept here too, because a program handles its events a moment later.
        !dragged? (atom false)
        note-distance! (fn [event]
                         (when (drag-column/far-enough? @!press event)
                           (reset! !dragged? true)))
        cancel! (fn []
                  (when @!press
                    (reset! !press nil)
                    (submit! {:type :data-grid.client/pointer-cancelled})))
        listeners
        {"pointerdown" (fn [native-event]
                         ;; The release before this can have been missed.
                         (cancel!)
                         (reset! !dragged? false)
                         (when-let [press (press-event native-event)]
                           (reset! !press press)
                           (submit! press)))
         "pointermove" (fn [native-event]
                         (cond
                           (nil? @!press) nil
                           (zero? (.-buttons native-event)) (cancel!)
                           :else
                           (let [event (pointer-event :data-grid.client/pointer-moved
                                                      native-event)]
                             (note-distance! event)
                             (submit! event))))
         "pointerup" (fn [native-event]
                       (when @!press
                         (submit! (pointer-event :data-grid.client/pointer-released
                                                 native-event))
                         (reset! !press nil))
                       ;; Also after a drag that was cancelled.
                       (when @!dragged?
                         (drop-next-click!)))
         "pointercancel" cancel!
         "keydown" (fn [native-event]
                     (when (= "Escape" (.-key native-event))
                       (cancel!)))}]
    (doseq [[event-name listener] listeners]
      (.addEventListener js/document event-name listener))
    (fn []
      (doseq [[event-name listener] listeners]
        (.removeEventListener js/document event-name listener)))))
