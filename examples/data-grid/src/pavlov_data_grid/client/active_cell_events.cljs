(ns pavlov-data-grid.client.active-cell-events
  "The page's side of the `active-cell` bthread: tell it about keys and about cells that
  are gone, and move the focus where it says.

  The rows of a grid are one stop for the Tab key: the active cell, and the controls in it.
  So each control in the other cells has a `tabindex` of -1. A row of filters is a form,
  and Tab goes through all of it while the active cell is there.

  The focus is on a cell, or on its first control if that is a button, a link or a
  checkbox. An element
  with `pavlov-enter` is where the Enter key leads from the cell that it is in. From
  another cell in its row, Enter clicks it. A button names the key that does the same in
  `aria-keyshortcuts`.")

(def ^:private cell-selector "[role=\"columnheader\"], [role=\"gridcell\"]")
(def ^:private row-selector ".data-grid__row, .data-grid__group-note")
(def ^:private list-selector ".data-grid__header, .data-grid__body, .data-grid__group-body")
(def ^:private control-selector "button, a[href], input, select, textarea, [tabindex]")

(defn- elements [root selector]
  (vec (js/Array.from (.querySelectorAll root selector))))

(defn- visible? [element]
  (and (.-isConnected element) (.checkVisibility element)))

(defn- grid-of [element]
  (.closest element "[data-grid-id]"))

(defn- grid-id-of [element]
  (.getAttribute (grid-of element) "data-grid-id"))

(defn- cell-of
  "The cell that an element is, or is in, or nil if it is elsewhere."
  [element]
  (let [cell (.closest element cell-selector)]
    (when (and cell (.closest cell ".data-grid__table"))
      cell)))

(defn- in-popover?
  "True for what a cell shows only when the user opens it."
  [cell element]
  (let [popover (.closest element "[popover]")]
    (and (some? popover) (.contains cell popover))))

(defn- controls-of [cell]
  (filterv #(and (not (in-popover? cell %)) (not (.-disabled %)))
           (elements cell control-selector)))

(defn- focus-target
  "What has the focus when a cell is the active one."
  [cell]
  (let [control (first (filter visible? (controls-of cell)))]
    (if (and control (.matches control "button, a, input[type=\"checkbox\"]"))
      control
      cell)))

;; Columns and rows, as the user sees them

(defn- headings-of
  "The visible columns of a grid, from left to right."
  [grid]
  (->> (elements grid ".data-grid__heading, .data-grid__lead-heading")
       (filter visible?)
       (mapv (fn [heading]
               {:column (or (.getAttribute heading "data-column")
                            (.getAttribute heading "data-lead"))
                :colindex (.getAttribute heading "aria-colindex")
                :left (.-left (.getBoundingClientRect heading))}))
       (sort-by :left)
       vec))

(defn- column-of
  "The column of a cell. The label of a group is in the first one."
  [headings cell]
  (let [colindex (.getAttribute cell "aria-colindex")]
    (:column (or (when-not (.matches cell ".data-grid__group-label")
                   (first (filter #(= colindex (:colindex %)) headings)))
                 (first headings)))))

(defn- cells-in [row]
  (filterv #(and (.matches % cell-selector) (visible? %))
           (js/Array.from (.-children row))))

(defn- cell-at
  "The cell of a column in a row, or the row's first if it has none."
  [headings row column]
  (let [cells (cells-in row)
        in-column (fn [column]
                    (first (filter #(= column (column-of headings %)) cells)))]
    (or (in-column column)
        (in-column (:column (first headings)))
        (first cells))))

(defn- rows-of [grid]
  (filterv visible? (elements grid row-selector)))

(defn- rows-in-list [rows-list]
  (filterv #(.matches % ".data-grid__row")
           (js/Array.from (.-children rows-list))))

(defn- lists-around
  "The lists of rows that a row is in, from the inside out, with its place in each, or that
  of the group that it is in."
  [row]
  (loop [element row
         found []]
    (let [rows-list (.closest (.-parentElement element) list-selector)
          child (first (filter #(.contains % element)
                               (js/Array.from (.-children rows-list))))
          own-row (if (.matches child ".data-grid__group-rows")
                    (.-previousElementSibling child)
                    child)
          found (conj found {:rows-list rows-list
                             :row (.indexOf (rows-in-list rows-list) own-row)})]
      (if (.matches rows-list ".data-grid__group-body")
        (recur (.-parentElement rows-list) found)
        found))))

;; Events

(def ^:private keys-of-cells
  #{"ArrowUp" "ArrowDown" "ArrowLeft" "ArrowRight" "Home" "End" "PageUp" "PageDown"
    "Enter" "Escape" " "})

(defn- select-control
  "What selects the row of a cell, if it is one that can be selected."
  [cell]
  (.querySelector (.closest cell row-selector) "[aria-keyshortcuts=\"Space\"]"))

(defn- for-active-cell?
  "True if a key is for the active cell, and not for the control that has the focus."
  [cell native-event]
  (let [key (.-key native-event)
        element (.-target native-event)
        editing? (.matches element (str "input:not([type=\"checkbox\"]), select, textarea,"
                                        " [contenteditable]"))]
    (and (contains? keys-of-cells key)
         (not (.-defaultPrevented native-event))
         (not (.-isComposing native-event))
         (not (.-altKey native-event))
         (not (.-metaKey native-event))
         (or (not (.-ctrlKey native-event)) (= "Home" key) (= "End" key))
         (or (not (.-shiftKey native-event)) (= "Enter" key) (= " " key))
         (not (in-popover? cell element))
         (cond
           (= "Enter" key) (= cell element)
           ;; On a control, it is for that.
           (= " " key) (and (= cell element) (some? (select-control cell)))
           ;; It closes what is open first.
           (= "Escape" key) (and (not= element (focus-target cell))
                                 (nil? (.querySelector cell ":popover-open")))
           :else (not editing?)))))

(defn- page-button
  "The button for a key: that of the innermost group with several pages, or of the grid."
  [cell key]
  (let [selector (str "[aria-keyshortcuts=\"" key "\"]")]
    (loop [group (.closest cell ".data-grid__group-rows")]
      (if group
        (let [button (.querySelector group (str ":scope > .data-grid__group-note " selector))]
          (if (and button (visible? button))
            button
            (recur (.closest (.-parentElement group) ".data-grid__group-rows"))))
        (first (filter #(nil? (.closest % ".data-grid__group-rows"))
                       (elements (grid-of cell) selector)))))))

(defn- key-event [cell native-event]
  (let [grid (grid-of cell)
        key (.-key native-event)
        headings (headings-of grid)
        columns (mapv :column headings)
        row (.closest cell row-selector)
        rows (rows-of grid)
        own-columns (mapv #(column-of headings %) (cells-in row))
        button (cond
                 (= " " key) (select-control cell)
                 (or (= "PageUp" key) (= "PageDown" key)) (page-button cell key))]
    {:type :data-grid.client/key-pressed
     :grid/id (grid-id-of cell)
     :key key
     :control? (.-ctrlKey native-event)
     :shift? (.-shiftKey native-event)
     :row (.indexOf rows row)
     :rows (count rows)
     :column (column-of headings cell)
     :columns columns
     :stops (filterv #(.includes own-columns %) columns)
     :in-rows? (some? (.closest cell ".data-grid__body"))
     :pavlov-send (when (and button (.hasAttribute button "pavlov-on-click"))
                    (.getAttribute button "pavlov-send"))}))

(defn- replaced-event
  [{:keys [column lists]} grid focus?]
  (let [rows (rows-of grid)
        ;; The rows themselves, or else those that their group is one of.
        {:keys [rows-list row]} (first (filter #(and (visible? (:rows-list %))
                                                     (seq (rows-in-list (:rows-list %))))
                                               lists))]
    {:type :data-grid.client/cells-replaced
     :grid/id (.getAttribute grid "data-grid-id")
     :places (if rows-list
               (filterv #(<= 0 %) (mapv #(.indexOf rows %) (rows-in-list rows-list)))
               [])
     :row row
     :column column
     :focus? focus?}))

;; The page

(defn- set-tab-stop!
  "A cell with filters has no `tabindex` when Tab must not stop at it. With -1, Chrome would
  also pass by the filters, because their row has `reading-flow`."
  [element stop?]
  (let [value (cond
                stop? "0"
                (.matches element ".data-grid__header-cell") nil
                :else "-1")]
    (when (not= value (.getAttribute element "tabindex"))
      (if value
        (.setAttribute element "tabindex" value)
        (.removeAttribute element "tabindex")))))

(defn- mark-tab-stops!
  "Let the Tab key reach only the active cell and its controls."
  [grid cell]
  (let [target (focus-target cell)
        filters (.closest cell ".data-grid__header-row")
        stop? (fn [element]
                (or (= target element)
                    (and (.contains (or filters cell) element)
                         (not (.matches element cell-selector)))))]
    (doseq [element (elements (.querySelector grid ".data-grid__table")
                              (str control-selector ", .data-grid__header-cell"))]
      (when-not (.closest element ".data-grid__table [popover]")
        (set-tab-stop! element (stop? element))))))

(defn- scroll-to!
  "Bring a cell into view. The headings stay at the top, and must not cover it."
  [grid cell]
  (let [table (.querySelector grid ".data-grid__table")
        header (.querySelector grid ".data-grid__header")]
    (set! (.. table -style -scrollPaddingTop)
          (if (.contains header cell) "" (str (.-offsetHeight header) "px")))
    (.scrollIntoView cell {:block "nearest" :inline "nearest"})))

(defn make-cells
  "Return `:move!`, a subscriber that does what the bthread requests, and `:attach!`, which
  starts to listen to the page and returns a function that stops."
  [submit!]
  (let [;; By grid ID, as {:cell :column :lists :gone?}. The last two are for when the
        ;; cell is gone from the page.
        !active (atom {})
        ;; The ID of the grid that has the focus among its cells. It stays when the browser
        ;; takes the focus away because the element is gone.
        !focused (atom nil)
        ;; True while this moves the focus, and not the user.
        !moving? (atom false)
        set-active! (fn [cell]
                      (let [grid (grid-of cell)]
                        (swap! !active assoc (grid-id-of cell)
                               {:cell cell
                                :column (column-of (headings-of grid) cell)
                                :lists (lists-around (.closest cell row-selector))
                                :gone? false})
                        (mark-tab-stops! grid cell)))
        focus! (fn [element]
                 (reset! !moving? true)
                 (.focus element {:preventScroll true})
                 (reset! !moving? false))
        go-to! (fn [{:keys [row column focus?] :as event}]
                 (let [grid (.querySelector js/document
                                            (str "[data-grid-id=\"" (:grid/id event) "\"]"))
                       rows (rows-of grid)]
                   (if (empty? rows)
                     ;; The page hides the grid.
                     (swap! !active dissoc (:grid/id event))
                     (let [row (nth rows (min row (dec (count rows))))
                           cell (cell-at (headings-of grid) row column)]
                       (set-active! cell)
                       (when focus?
                         (focus! (focus-target cell))
                         (scroll-to! grid cell))))))
        enter! (fn [event]
                 (when-let [cell (:cell (get @!active (:grid/id event)))]
                   (let [marked #(first (filter visible? (elements % "[pavlov-enter]")))
                         control (or (marked cell)
                                     (first (filter visible? (controls-of cell))))]
                     (if control
                       (focus! control)
                       (some-> (marked (.closest cell row-selector)) (.click))))))
        ;; The focus is where the browser puts it when it takes an element away.
        focus-lost? (fn [grid]
                      (let [element (.-activeElement js/document)]
                        (and (= @!focused (.getAttribute grid "data-grid-id"))
                             (or (nil? element)
                                 (= (.-body js/document) element)
                                 (not (visible? element))))))
        check! (fn [grid]
                 (let [grid-id (.getAttribute grid "data-grid-id")
                       {:keys [cell gone?] :as active} (get @!active grid-id)
                       lost? (focus-lost? grid)]
                   (cond
                     (nil? cell)
                     (when-let [cell (some-> (first (rows-of grid)) cells-in first)]
                       (set-active! cell))

                     gone? nil

                     (or lost? (not (visible? cell)))
                     (do (swap! !active assoc-in [grid-id :gone?] true)
                         (submit! (replaced-event active grid lost?)))

                     :else (mark-tab-stops! grid cell))))
        listeners
        {"focusin" (fn [native-event]
                     (let [cell (cell-of (.-target native-event))]
                       (reset! !focused (when cell (grid-id-of cell)))
                       (when cell
                         (set-active! cell)
                         (when-not @!moving?
                           (submit! {:type :data-grid.client/cell-focused
                                     :grid/id (grid-id-of cell)})))))
         "focusout" (fn [native-event]
                      (let [element (.-target native-event)]
                        ;; An element that is being taken away is gone a moment later.
                        (js/queueMicrotask
                         (fn []
                           (when (and (visible? element)
                                      (= (.-body js/document) (.-activeElement js/document)))
                             (reset! !focused nil))))))
         "keydown" (fn [native-event]
                     (let [cell (cell-of (.-target native-event))]
                       (when (and cell (for-active-cell? cell native-event))
                         (.preventDefault native-event)
                         (submit! (key-event cell native-event)))))}]
    {:move! (fn [event _program]
              (case (:type event)
                :data-grid.client/cell-requested (go-to! event)
                :data-grid.client/cell-entered (enter! event)
                nil))
     :attach! (fn []
                (let [observers
                      (mapv (fn [grid]
                              (let [observer (js/MutationObserver. #(check! grid))]
                                (check! grid)
                                (.observe observer grid {:childList true
                                                         :subtree true
                                                         :attributes true
                                                         :attributeFilter ["hidden"]})
                                observer))
                            (elements js/document "[data-grid-id]"))]
                  (doseq [[event-name listener] listeners]
                    (.addEventListener js/document event-name listener))
                  (fn []
                    (doseq [observer observers]
                      (.disconnect observer))
                    (doseq [[event-name listener] listeners]
                      (.removeEventListener js/document event-name listener)))))}))
