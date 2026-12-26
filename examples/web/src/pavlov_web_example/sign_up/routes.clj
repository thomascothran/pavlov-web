(ns pavlov-web-example.sign-up.routes
  (:require [pavlov-web-example.sign-up.handlers :as handlers]))

(defn get-routes
  [_options]
  [["/sign-up"
    {:get handlers/sign-up-shell}]
   ["/sign-up-squint"
    {:get (fn [req]
            (handlers/sign-up-shell (assoc req :pavlov/compiler :squint)))}]
   ["/sign-up/submissions"
    {:post handlers/save-submission}]])
