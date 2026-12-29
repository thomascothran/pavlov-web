(ns pavlov-data-grid.client.translate-click
  (:require [tech.thomascothran.pavlov.web.dom.event-translators :as event-translators]))

(defn translate-click
  "Like Pavlov's own translator, and also say whether the Shift key was down."
  [native-event context]
  (assoc (event-translators/default-click-translator native-event context)
         :data-grid.client/shift? #?(:cljs (.-shiftKey native-event)
                                     :clj nil)))
