(ns pavlov-data-grid.client.address
  "The views of a page's grids, in the part of its address after the `#`:

      #orders.sort=total.desc&orders.page=3&order-lines.size=100

  Browsers do not send that part to a server, so what users filter by stays out of
  its logs."
  (:require [clojure.string :as str]
            [tech.thomascothran.pavlov.bthread :as b]))

(def ^:private max-length
  "A longer one is ignored. A server closes the connection if a message is too
  long, and the browser would send the same again when it reconnects."
  8000)

(defn- encode [text]
  #?(:cljs (js/encodeURIComponent text)
     :clj (str/replace (java.net.URLEncoder/encode ^String text "UTF-8") "+" "%20")))

(defn- decode
  "Return nil for text that is not encoded in the right way."
  [text]
  (try
    #?(:cljs (js/decodeURIComponent text)
       :clj (java.net.URLDecoder/decode ^String (str/replace text "+" "%2B") "UTF-8"))
    (catch #?(:cljs :default :clj IllegalArgumentException) _
      nil)))

(defn views->fragment
  "Without the `#`. It is empty if every grid shows its default view."
  [grid-ids views]
  (str/join "&"
            (for [grid-id grid-ids
                  [param-name text] (get views grid-id [])]
              (str grid-id "." (encode param-name) "=" (encode text)))))

(defn fragment->views
  "Return a map of grid ID to `[[name text]]`. Leave out what is not a grid's."
  [grid-ids fragment]
  (let [parts (if (<= (count fragment) max-length)
                (str/split fragment #"&")
                [])]
    (into {}
          (for [grid-id grid-ids]
            (let [prefix (str grid-id ".")]
              [grid-id
               (vec (for [part parts
                          :let [equals (str/index-of part "=")]
                          :when (and equals (str/starts-with? part prefix))
                          :let [param-name (decode (subs part (count prefix) equals))
                                text (decode (subs part (inc equals)))]
                          :when (and param-name text)]
                      [param-name text]))])))))

(defn make-address-bthread
  "Ask for the page's address to follow the views that the server confirms."
  [grid-ids views]
  (b/step
   (fn [state event]
     (let [views (or state views)
           views (cond
                   (= :data-grid.client/address-opened (:type event))
                   (:views event)

                   (= :data-grid.client/view-confirmed (:type event))
                   (assoc views (:grid/id event) (:params event))

                   :else views)]
       [views
        (cond-> {:wait-on #{:data-grid.client/address-opened
                            :data-grid.client/view-confirmed}}
          (= :data-grid.client/view-confirmed (:type event))
          (assoc :request #{{:type :data-grid.client/address-changed
                             :fragment (views->fragment grid-ids views)}}))]))))
