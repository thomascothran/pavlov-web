(ns pavlov-data-grid.client.resize-column
  "The widths of the columns, which only the browser knows. They depend on its window, and
  the server has no use for them.

  A column begins with a share of the room. Once the user gives it a width, it keeps that.
  So do the columns to its left, which would otherwise move, and its edge would not stay
  under the pointer."
  (:require [clojure.string :as str]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private min-width
  "In pixels."
  56)

(defn- width-ops
  "Put the widths of one grid in CSS variables, which `columns-style` in
  `pavlov-data-grid.view` uses. This owns the style of the grid's frame."
  [widths grid-id]
  [{:selector (str "[data-grid-id=\"" grid-id "\"] .data-grid__frame")
    :kind :call
    :member "setAttribute"
    :args ["style" (str/join "; " (for [[column width] (get widths grid-id)]
                                    (str "--dg-width-" column ": " width "px")))]}])

(def ^:private mark-op
  "It is there while the user drags an edge."
  {:selector "html" :kind :call :member "setAttribute" :args ["data-grid-resizing" ""]})

(def ^:private unmark-op
  {:selector "html" :kind :call :member "removeAttribute" :args ["data-grid-resizing"]})

(defn- apply-ops [ops]
  {:request #{{:type :pavlov.web.dom/ops :ops ops}}})

(defn- resized
  "The widths when the pointer is at `event`. The press has the widths that the columns
  had then, up to the one whose edge it is on."
  [widths {:keys [column columns] :as press} event]
  (let [moved (- (:x event) (:x press))]
    (reduce (fn [widths {width :width id :column}]
              (assoc-in widths [(:grid/id press) id]
                        (if (= column id)
                          (max min-width (+ width moved))
                          width)))
            widths
            columns)))

(def ^:private pointer-events
  #{:data-grid.client/edge-pressed
    :data-grid.client/edge-moved
    :data-grid.client/edge-released
    :data-grid.client/edge-cancelled})

(defn- wait-for-press
  "Wait for a press on an edge, or for a column to have its automatic width again. The
  state has the `:widths`, as `{grid-id {column px}}`."
  [{:keys [event state]}]
  (let [state (or state {:widths {}})]
    (case (:type event)
      :data-grid.client/edge-pressed
      {:state (assoc state :press event :before (:widths state))
       :bid {:wait-on pointer-events}}

      :data-grid.client/width-reset
      (let [widths (update (:widths state) (:grid/id event) dissoc (:column event))]
        {:state {:widths widths}
         :bid (apply-ops (width-ops widths (:grid/id event)))
         :next-step :current})

      {:state state
       :bid {:wait-on #{:data-grid.client/edge-pressed :data-grid.client/width-reset}}
       :next-step :current})))

(defn- follow
  "Follow the pointer until it is released, or the drag is cancelled."
  [{:keys [event state]}]
  (let [{:keys [press before widths]} state
        end (fn [widths]
              {:state {:widths widths}
               :bid (apply-ops (conj (width-ops widths (:grid/id press)) unmark-op))
               :next-step :first})]
    (case (:type event)
      :data-grid.client/edge-moved
      (let [widths (resized before press event)]
        {:state (assoc state :widths widths)
         :bid (apply-ops (conj (width-ops widths (:grid/id press)) mark-op))
         :next-step :current})

      :data-grid.client/edge-released (end widths)
      :data-grid.client/edge-cancelled (end before)

      ;; The release before this was missed.
      :data-grid.client/edge-pressed
      {:state {:widths widths :press event :before widths}
       :bid {:wait-on pointer-events}
       :next-step :current}

      ;; Our own request.
      {:bid {:wait-on pointer-events}
       :next-step :current})))

(defn make-resize-column-bthread []
  (b/scenario [wait-for-press follow]))
