(ns pavlov-data-grid-demo.client
  (:require [pavlov-data-grid.client :as data-grid]))

(data-grid/init! {:ws-path (.getAttribute (.-body js/document) "data-ws-path")})
