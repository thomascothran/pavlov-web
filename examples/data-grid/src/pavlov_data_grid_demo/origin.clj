(ns pavlov-data-grid-demo.origin
  "Browsers let any website open a WebSocket to any server. CORS does not apply,
  so the server has to check which site is asking."
  (:require [clojure.string :as str])
  (:import (java.net URI URISyntaxException)))

(defn- origin->host
  "Return the host and port of an Origin header, or nil if it is not valid."
  [origin]
  (try
    (let [uri (URI. origin)]
      (when (and (.getHost uri)
                 (nil? (.getRawUserInfo uri)))
        (.getRawAuthority uri)))
    (catch URISyntaxException _
      nil)))

(defn- allowed-origin?
  [allowed-origins {:keys [headers]}]
  (let [origin (get headers "origin")
        host (get headers "host")]
    (or
     ;; Browsers always send an origin with a WebSocket request. Other programs
     ;; can send any origin they like, so refusing them here would not help.
     (nil? origin)
     (contains? allowed-origins origin)
     ;; Leaves out the scheme, which differs behind an HTTPS proxy.
     (when-let [origin-host (origin->host origin)]
       (and host
            (str/includes? origin "://")
            (.equalsIgnoreCase ^String origin-host ^String host))))))

(defn wrap-allowed-origin
  "Ring middleware that answers 403 to a page from another website, unless its
  origin is in `allowed-origins`, a set such as `#{\"https://app.example.com\"}`.

  This stops other websites from acting through a visitor's browser. It does not
  replace authentication, or checking each event a client sends."
  [handler allowed-origins]
  (let [allowed-origins (set allowed-origins)]
    (fn [request]
      (if (allowed-origin? allowed-origins request)
        (handler request)
        {:status 403
         :headers {"content-type" "text/plain; charset=utf-8"}
         :body "Origin not allowed"}))))
