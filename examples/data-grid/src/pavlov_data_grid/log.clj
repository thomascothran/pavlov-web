(ns pavlov-data-grid.log
  "What goes wrong is written here, and not sent to the browser.")

(defn failure
  "The message can hold values from the database, so it stays on the server."
  [doing grid-id error]
  (binding [*out* *err*]
    (println (str "[data-grid] " doing " failed grid=" grid-id
                  " error=" (ex-message error)))))
