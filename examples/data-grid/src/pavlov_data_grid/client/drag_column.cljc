(ns pavlov-data-grid.client.drag-column
  "Drag a column to a place that takes it.

  The markup says what can be dragged, and where to. See `drag-attributes` and
  `drop-attributes` in `pavlov-data-grid.view`. So this does not know what a drop does."
  (:require [clojure.string :as str]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private start-distance
  "In pixels. A press that moves less is a click."
  5)

(def ^:private marker-gap
  "In pixels, from an item to the marker beside it."
  3)

(defn far-enough?
  "True if the pointer has moved so far from the press that this is a drag."
  [source event]
  (let [dx (- (:x event) (:x source))
        dy (- (:y event) (:y source))]
    (<= (* start-distance start-distance) (+ (* dx dx) (* dy dy)))))

(defn- accepting-zone
  "The zone under the pointer, if it takes the column. One of another grid does not."
  [source event]
  (let [zone (:zone event)]
    (when (and zone
               (= (:grid/id source) (:grid/id zone))
               (some #(= (:column source) %) (str/split (:accepts zone) #" ")))
      zone)))

(defn- index-at
  "The index of the item that the pointer is before, or the number of items if it is after
  them all. Items can be on several lines."
  [items x y]
  (let [y (if (seq items)
            (-> y
                (max (apply min (map :top items)))
                (min (apply max (map :bottom items))))
            y)
        before? (fn [{:keys [left top right bottom]}]
                  (or (< y top)
                      (and (<= y bottom) (< x (/ (+ left right) 2)))))]
    (count (take-while #(not (before? %)) items))))

(defn- marker-style
  "Where the marker is within a zone, as CSS variables. There is none without items."
  [{:keys [left top right items]} index]
  (if (empty? items)
    ""
    (let [previous (when (pos? index) (nth items (dec index)))
          following (when (< index (count items)) (nth items index))
          same-line? (and previous following (= (:top previous) (:top following)))
          item (or following previous)
          x (cond
              same-line? (/ (+ (:right previous) (:left following)) 2)
              following (- (:left following) marker-gap)
              :else (+ (:right previous) marker-gap))
          ;; Items can go up to the edges of the zone.
          x (-> x (max (+ left 2)) (min (- right 2)))]
      (str "--dg-drop-x: " (- x left) "px; "
           "--dg-drop-y: " (- (:top item) top) "px; "
           "--dg-drop-height: " (- (:bottom item) (:top item)) "px"))))

;; DOM ops

(defn- in-grid [source selector]
  (str "[data-grid-id=\"" (:grid/id source) "\"] " selector))

(defn- set-attribute [selector attribute value]
  {:selector selector :kind :call :member "setAttribute" :args [attribute value]})

(defn- remove-attribute [selector attribute]
  {:selector selector :kind :call :member "removeAttribute" :args [attribute]})

(defn- set-property [selector property value]
  {:selector selector :kind :set :member property :value value})

(defn- move-ops
  [source event]
  (let [zones (in-grid source (str "[pavlov-accepts~=\"" (:column source) "\"]"))
        {:keys [items] :as zone} (accepting-zone source event)]
    [(set-attribute (in-grid source ".data-grid__ghost") "style"
                    (str "transform: translate(" (:x event) "px, " (:y event) "px)"))
     (set-attribute zones "data-drop" (if zone "over" "ready"))
     (set-attribute zones "style"
                    (if zone
                      (marker-style zone (index-at items (:x event) (:y event)))
                      ""))]))

(defn- start-ops
  [source event]
  (into [(set-attribute "html" "data-grid-dragging" "")
         (set-attribute (in-grid source (str "[pavlov-drag=\"" (:column source) "\"]"))
                        "data-dragged" "")
         (set-property (in-grid source ".data-grid__ghost") "textContent" (:label source))
         (set-property (in-grid source ".data-grid__ghost") "hidden" false)]
        (move-ops source event)))

(defn- end-ops
  "The server may have changed what a chip stands for by now, so this names no column."
  [source]
  [(remove-attribute "html" "data-grid-dragging")
   (remove-attribute (in-grid source "[data-dragged]") "data-dragged")
   (set-property (in-grid source ".data-grid__ghost") "hidden" true)
   (remove-attribute (in-grid source "[data-drop]") "style")
   (remove-attribute (in-grid source "[data-drop]") "data-drop")])

(defn- apply-ops [ops]
  {:request #{{:type :pavlov.web.dom/ops :ops ops}}})

;; Steps

(def ^:private pointer-events
  #{:data-grid.client/pointer-pressed
    :data-grid.client/pointer-moved
    :data-grid.client/pointer-released
    :data-grid.client/pointer-cancelled})

(defn- wait-for-drag
  "Wait for a press on a column, and then until the pointer is far enough from there. The
  state is that press."
  [{:keys [event state]}]
  (let [event-type (:type event)]
    (cond
      (= :data-grid.client/pointer-pressed event-type)
      {:state event
       :bid {:wait-on pointer-events}
       :next-step :current}

      (and state (= :data-grid.client/pointer-moved event-type))
      (if (far-enough? state event)
        {:bid (apply-ops (start-ops state event))}
        {:bid {:wait-on pointer-events}
         :next-step :current})

      :else
      {:state nil
       :bid {:wait-on #{:data-grid.client/pointer-pressed}}
       :next-step :current})))

(defn- drop-message
  "What the zone sends, with the column and its place, or nil if there is no zone."
  [source {:keys [x y] :as event}]
  (when-let [{:keys [items pavlov-send]} (accepting-zone source event)]
    (let [index (index-at items x y)]
      {:type :data-grid.client/message
       :pavlov-send pavlov-send
       :data-grid.client/dropped {:column (:column source)
                                  :before (when (< index (count items))
                                            (:column (nth items index)))}})))

(defn- follow
  "Follow the pointer until the end of the drag."
  [{:keys [event state]}]
  (let [event-type (:type event)
        message (when (= :data-grid.client/pointer-released event-type)
                  (drop-message state event))]
    (cond
      (= :data-grid.client/pointer-moved event-type)
      {:bid (apply-ops (move-ops state event))
       :next-step :current}

      ;; Our own request.
      (= :pavlov.web.dom/ops event-type)
      {:bid {:wait-on pointer-events}
       :next-step :current}

      ;; This step then ends the drag, when it sees the message.
      message
      {:bid {:request #{message}}
       :next-step :current}

      :else
      {:bid (apply-ops (end-ops state))
       :next-step :first})))

(defn make-drag-column-bthread []
  (b/scenario [wait-for-drag follow]))
