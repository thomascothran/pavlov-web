(ns pavlov-data-grid.client.copy-events
  "The page's side of the `copy-rows` bthread: the clipboard, and the keys to copy.

  Control and C copy the selected rows, or the cell that has the focus if there are none. A
  text that the user has marked, or a field, copies as it does anywhere.")

(def ^:private message-ms
  "How long to say what was copied."
  4000)

(defn- visible? [element]
  (and (some? element) (.checkVisibility element)))

(defn- shown-text
  "The text of a cell, without its controls. For a group that is its value."
  [cell]
  (let [value (.querySelector cell ".data-grid__group-value")]
    (.trim (.-innerText (or value cell)))))

(defn- flash!
  "Show which cell was copied."
  [cell]
  (.setAttribute cell "data-copied" "")
  (js/setTimeout #(.removeAttribute cell "data-copied") 600))

(defn- marked-text? []
  (not (.-isCollapsed (.getSelection js/window))))

(defn- write-later!
  "Start to write a text that comes later. Return `{:resolve! :reject!}`, or nil if this
  browser cannot. `finish!` gets true if it worked."
  [finish!]
  (let [clipboard (.-clipboard js/navigator)]
    (when (and clipboard (.-ClipboardItem js/window))
      (let [!pending (atom nil)
            text (js/Promise. (fn [resolve reject]
                                (reset! !pending {:resolve! resolve :reject! reject})))]
        (-> (.write clipboard [(js/ClipboardItem. (js-obj "text/plain" text))])
            (.then #(finish! true) #(finish! false)))
        @!pending))))

(defn- write-now!
  "The old way, which a page without HTTPS has to use. Return true if it worked."
  [text]
  (let [!written? (atom false)
        listener (fn [native-event]
                   (.stopImmediatePropagation native-event)
                   (.preventDefault native-event)
                   (.setData (.-clipboardData native-event) "text/plain" text)
                   (reset! !written? true))]
    (.addEventListener js/document "copy" listener true)
    (.execCommand js/document "copy")
    (.removeEventListener js/document "copy" listener true)
    @!written?))

(defn make-clipboard
  "Return `:follow!`, a subscriber that does what the bthread requests, and `:attach!`,
  which starts to listen to the page and returns a function that stops."
  [submit!]
  (let [!pending (atom nil)
        !timer (atom nil)
        finish! (fn [written?]
                  (submit! {:type :data-grid.client/copy-finished :written? written?}))
        on-copy
        (fn [native-event]
          (let [element (.-activeElement js/document)
                grid (some-> element (.closest "[data-grid-id]"))]
            (when (and grid
                       (not (.-defaultPrevented native-event))
                       (not (marked-text?))
                       (not (.matches element (str "input:not([type=\"checkbox\"]), select,"
                                                   " textarea"))))
              (let [grid-id (.getAttribute grid "data-grid-id")
                    cell (.closest element ".data-grid__body [role=\"gridcell\"]")
                    text (when cell (shown-text cell))]
                (cond
                  (visible? (.querySelector grid ".data-grid__copy"))
                  (do (.preventDefault native-event)
                      (submit! {:type :data-grid.client/copy-requested
                                :pavlov-grid grid-id}))

                  (seq text)
                  (do (.preventDefault native-event)
                      (.setData (.-clipboardData native-event) "text/plain" text)
                      (flash! cell)
                      (submit! {:type :data-grid.client/copied
                                :grid/id grid-id
                                :message "Copied the cell"})))))))]
    {:follow! (fn [event _program]
                (case (:type event)
                  :data-grid.client/copy-started
                  (reset! !pending (write-later! finish!))

                  :data-grid.client/copy-loaded
                  (let [{:keys [resolve! reject!]} @!pending
                        text (:text event)]
                    (reset! !pending nil)
                    (cond
                      (nil? resolve!) (finish! (and (some? text) (write-now! text)))
                      (nil? text) (reject! "There is nothing to copy")
                      :else (resolve! (js/Blob. [text] {:type "text/plain"}))))

                  :data-grid.client/copied
                  (do (js/clearTimeout @!timer)
                      (reset! !timer
                              (js/setTimeout
                               #(submit! {:type :data-grid.client/copied-long-ago})
                               message-ms)))

                  nil))
     :attach! (fn []
                (.addEventListener js/document "copy" on-copy)
                (fn []
                  (js/clearTimeout @!timer)
                  (.removeEventListener js/document "copy" on-copy)))}))
