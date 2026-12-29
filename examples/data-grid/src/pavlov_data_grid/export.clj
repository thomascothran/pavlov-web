(ns pavlov-data-grid.export
  "Downloads of a grid's rows as CSV.

  A click in the browser is an event on its WebSocket, which has the view and what the user
  may see. A download is another request. A random token joins the two: it is in the
  download's address, works once, and only for a minute."
  (:require [clojure.string :as str]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as result-set]
            [pavlov-data-grid.log :as log]
            [pavlov-data-grid.sql :as sql]
            [pavlov-data-grid.text-table :as text-table]
            [ring.core.protocols :as protocols]
            [tech.thomascothran.pavlov.bprogram :as bp])
  (:import (java.io OutputStream OutputStreamWriter)
           (java.nio.charset StandardCharsets)
           (java.security SecureRandom)
           (java.sql Connection PreparedStatement ResultSet)
           (java.util Base64)))

(def ^:private lifetime-ms 60000)

(def ^:private fetch-size
  "How many rows PostgreSQL's driver keeps in memory."
  500)

(defonce ^:private random (SecureRandom.))

(defn- make-token []
  (let [token (byte-array 24)]
    (.nextBytes ^SecureRandom random token)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) token)))

(defn- now-ms []
  (quot (System/nanoTime) 1000000))

(defn make-store
  "The downloads that wait for their request, by token. They are in this process only."
  []
  (atom {}))

(defn- keep-waiting
  "Leave out what is too old, and what the same browser asked for before, so that nobody can
  fill the memory."
  [exports owner now]
  (into {}
        (remove (fn [[_ export]]
                  (or (= owner (:owner export))
                      (<= (:expires-at export) now))))
        exports))

(defn- take-export!
  [!store token]
  (let [[before] (swap-vals! !store dissoc token)
        export (get before token)]
    (when (and export (< (now-ms) (:expires-at export)))
      export)))

(defn make-subscriber
  "Return a subscriber for one browser's bprogram. It answers each
  `:data-grid/export-requested` with `:data-grid/export-ready` and the `:url`, which is
  `path` and a token.

  `:scopes` is a map of grid ID to what this browser may see. See `db/make-subscriber`."
  [{:keys [grids scopes path !store]}]
  (let [connection-id (Object.)]
    (fn [{grid-id :grid/id :as event} program]
      (when (= :data-grid/export-requested (:type event))
        (let [token (make-token)
              owner [connection-id grid-id]
              now (now-ms)]
          (swap! !store (fn [exports]
                          (assoc (keep-waiting exports owner now) token
                                 {:owner owner
                                  :expires-at (+ now lifetime-ms)
                                  :grid-id grid-id
                                  :grid (get grids grid-id)
                                  :scope (get scopes grid-id)
                                  :request (select-keys event [:parts :row-keys])})))
          (bp/submit-event! program
                            (assoc (select-keys event [:grid/id :request/id])
                                   :type :data-grid/export-ready
                                   :url (str path token)))))
      nil)))

(defn- close-all!
  [closeables]
  (doseq [^java.lang.AutoCloseable closeable closeables]
    (try
      (some-> closeable .close)
      (catch Exception _ nil))))

(defn- open-rows!
  "Run the query. Return the open `:results`, the `:columns`, and `:close!`."
  [{:keys [grid scope request]}]
  (let [{:keys [datasource config]} grid
        {:keys [max-rows timeout-seconds]} (:export config)
        {:keys [query columns]} (sql/all-rows-query grid scope (assoc request
                                                                      :limit max-rows))
        ;; PostgreSQL's driver reads all rows into memory if each statement is its own
        ;; transaction, or if there is no fetch size.
        connection ^Connection (jdbc/get-connection datasource {:auto-commit false})
        !statement (volatile! nil)
        close! (fn []
                 (close-all! [@!statement])
                 (try (.rollback connection) (catch Exception _ nil))
                 (close-all! [connection]))]
    (try
      (let [statement (vreset! !statement
                               (jdbc/prepare connection query {:fetch-size fetch-size
                                                               :timeout timeout-seconds}))]
        {:results (.executeQuery ^PreparedStatement statement)
         :columns columns
         :close! close!})
      (catch Throwable error
        (close!)
        (throw error)))))

(defn- write-rows!
  "Write each row as it is read."
  [{:keys [^ResultSet results columns]} config ^OutputStream out]
  (let [labels (into {} (map (juxt :id :label)) (:columns config))
        writer (OutputStreamWriter. out StandardCharsets/UTF_8)
        metadata (.getMetaData results)
        places (range 1 (inc (count columns)))]
    ;; Without this mark, Excel does not take the text for UTF-8.
    (.write writer "\uFEFF")
    (.write writer ^String (text-table/line "," (map labels columns)))
    (while (.next results)
      (.write writer ^String
              (text-table/line "," (map #(result-set/read-column-by-index
                                          (.getObject results (int %)) metadata %)
                                        places))))
    (.flush writer)))

(defn- file-name
  [label]
  (let [text (-> (str/lower-case label)
                 (str/replace #"[^a-z0-9]+" "-")
                 (str/replace #"^-|-$" ""))]
    (str (if (= "" text) "rows" text) ".csv")))

(defn- respond
  [{:keys [grid grid-id] :as export}]
  (let [{:keys [config]} grid
        {:keys [close!] :as rows} (open-rows! export)]
    {:status 200
     :headers {"content-type" "text/csv; charset=utf-8"
               "content-disposition" (str "attachment; filename=\""
                                          (file-name (:label config)) "\"")
               "cache-control" "no-store"
               "x-content-type-options" "nosniff"}
     :body (reify protocols/StreamableResponseBody
             (write-body-to-stream [_ _response out]
               (try
                 (write-rows! rows config out)
                 ;; Only now, because that ends the file as if it were whole.
                 (.close ^OutputStream out)
                 (catch Throwable error
                   ;; The user may have cancelled it. The server must see the error, to
                   ;; break off the connection.
                   (log/failure "export" grid-id error)
                   (throw error))
                 (finally (close!)))))}))

(defn- text-response
  [status text]
  {:status status
   :headers {"content-type" "text/plain; charset=utf-8" "cache-control" "no-store"}
   :body text})

(defn make-handler
  "The Ring handler for downloads. The last part of the address is the token."
  [!store]
  (fn [{:keys [request-method uri]}]
    (let [token (last (str/split (or uri "") #"/"))]
      (if-let [export (when (= :get request-method)
                        (take-export! !store token))]
        (try
          (respond export)
          (catch Throwable error
            (log/failure "export" (:grid-id export) error)
            (text-response 500 "Could not export the rows")))
        (text-response 404 "This download is no longer there. Export the rows again.")))))
