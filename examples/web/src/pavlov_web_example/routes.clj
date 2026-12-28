(ns pavlov-web-example.routes
  (:require [pavlov-web-example.browser-only.routes :as browser-only-routes]
            [pavlov-web-example.data-grid-demo.routes :as data-grid-demo-routes]
            [pavlov-web-example.game-of-life.routes :as game-of-life-routes]
            [pavlov-web-example.sign-up.routes :as sign-up-routes]))

(defn app-routes
  [options]
  (into []
        (concat (browser-only-routes/get-routes options)
                (data-grid-demo-routes/get-routes options)
                (game-of-life-routes/get-routes options)
                (sign-up-routes/get-routes options))))
