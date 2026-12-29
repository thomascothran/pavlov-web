(ns pavlov-data-grid.db
  "Run a grid's queries outside its bprogram."
  (:require [clojure.string :as str]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as result-set]
            [pavlov-data-grid.log :as log]
            [pavlov-data-grid.sql :as sql]
            [tech.thomascothran.pavlov.bprogram :as bp])
  (:import (java.sql PreparedStatement ResultSet Statement Types)
           (java.util.concurrent ExecutorService Executors ThreadFactory)))

(defonce ^:private executor
  ;; Pavlov's IO uses virtual threads. A driver written in C, such as DuckDB's,
  ;; holds on to the thread under a virtual one for the whole query. There are
  ;; few of those, so slow queries could hold up every other virtual thread.
  (delay
    (Executors/newCachedThreadPool
     (reify ThreadFactory
       (newThread [_ runnable]
         (doto (Thread. ^Runnable runnable "data-grid-query")
           (.setDaemon true)))))))

(defn- in-background
  "Run `f` on a thread for queries."
  [doing grid-id f]
  (.execute ^ExecutorService @executor
            (fn []
              (try
                (f)
                (catch Throwable error
                  (log/failure doing grid-id error))))))

;; A running query is an atom with a map. It has `:statement` and `:started-at`
;; while the statement runs, and `:cancelled?` once nobody waits for the answer.

(def ^:private cancel-after-ms
  "PostgreSQL ignores a cancel that comes before it has begun on the query. The
  driver then takes the query for cancelled, and will not cancel it again, not
  even when its time is up. We saw this within 5 ms of the start, and not after
  50 ms."
  250)

(defn- cancel!
  "Stop a query, or keep it from starting. This may wait for a moment."
  [!running]
  (let [{:keys [statement started-at]} (swap! !running assoc :cancelled? true)]
    (when statement
      (let [running-ms (quot (- (System/nanoTime) started-at) 1000000)]
        (Thread/sleep (long (max 0 (- cancel-after-ms running-ms)))))
      (locking !running
        (when-let [statement (:statement @!running)]
          (.cancel ^Statement statement))))))

(defn- execute!
  "Return the result as a vector of the column names, and then of each row's
  values. Return nil if the query was cancelled before it began."
  [!running {:keys [datasource config]} query]
  (jdbc/on-connection [connection datasource]
    (with-open [statement (jdbc/prepare connection query
                                        {:timeout (:timeout-seconds config)})]
      (when-not (:cancelled? (swap! !running assoc
                                    :statement statement
                                    :started-at (System/nanoTime)))
        (try
          (jdbc/execute! statement nil
                         {:builder-fn result-set/as-unqualified-arrays})
          (finally
            ;; A connection from a pool goes on to other work. With the lock, a
            ;; late cancel cannot reach that.
            (locking !running
              (swap! !running dissoc :statement))))))))

(defn- fetch-page
  [!running grid scope parts]
  (let [{:keys [query limit result]} (sql/page-query grid scope parts)
        rows (rest (execute! !running grid query))]
    {:type :data-grid/rows-loaded
     :rows (mapv #(zipmap (:keys result) %) (take limit rows))
     :group-by (:group-by result)
     :more? (< limit (count rows))}))

(defn- fetch-selected
  "The rows with some keys, for the clipboard."
  [!running grid scope request]
  (let [{:keys [query columns]} (sql/all-rows-query grid scope request)]
    {:type :data-grid/rows-loaded
     :columns columns
     :rows (mapv #(zipmap columns %) (rest (execute! !running grid query)))}))

(defn- fetch-count
  [!running grid scope parts]
  (let [{:keys [query result]} (sql/count-query grid scope parts)
        [_names [total]] (execute! !running grid query)]
    {:type :data-grid/count-loaded
     :total total
     :group-by (:group-by result)}))

(defn- failure
  "Drivers report a timeout in different ways, so this goes by the time taken."
  [{:keys [config]} started-at]
  (let [seconds (/ (- (System/nanoTime) started-at) 1e9)]
    {:type :data-grid/query-failed
     :reason (if (<= (:timeout-seconds config) seconds) :timeout :error)}))

(defn- answer
  "The event that answers a query, or nil if it was cancelled."
  [!running grid scope {:keys [purpose parts] grid-id :grid/id :as event}]
  (let [started-at (System/nanoTime)
        result (try
                 (case purpose
                   (:rows :group) (fetch-page !running grid scope parts)
                   :count (fetch-count !running grid scope parts)
                   :copy (fetch-selected !running grid scope
                                         (select-keys event [:parts :row-keys])))
                 (catch Throwable error
                   (when-not (:cancelled? @!running)
                     (log/failure "query" grid-id error)
                     (failure grid started-at))))]
    (when-not (:cancelled? @!running)
      result)))

(defn- outdated?
  "True if `event` leaves nobody waiting for the answer to a query, which `query-key`
  names. A new page has other groups, and a group that is closed or opened again has no
  use for its old rows, nor for those of the groups inside it."
  [event [grid-id purpose group :as query-key]]
  (and (= grid-id (:grid/id event))
       (case (:type event)
         :data-grid/query-requested
         (or (= query-key ((juxt :grid/id :purpose :group) event))
             (and (= :group purpose) (= :rows (:purpose event))))

         (:data-grid/group-opened :data-grid/group-closed)
         (and (= :group purpose)
              (= (:group event) (take (count (:group event)) group)))

         false)))

(defn make-subscriber
  "Return a subscriber for one browser's bprogram. It answers each
  `:data-grid/query-requested` with `:data-grid/rows-loaded`,
  `:data-grid/count-loaded` or `:data-grid/query-failed`.

  A query has the `:purpose` `:rows` or `:count`, `:group` for the rows of the open group
  at the address `:group`, or `:copy` for the rows with some `:row-keys`. A newer query cancels an older one with the same grid,
  purpose and group, which then has no answer. A new page and a group that closes cancel
  the queries of groups. When the browser disconnects, all of its queries are cancelled.

  - `:grids` is a map of grid ID to grid
  - `:scopes` is a map of grid ID to a HoneySQL condition, or nil, that limits
    what this browser may see"
  [{:keys [grids scopes]}]
  (let [!queries (atom {})
        cancel-where! (fn [outdated?]
                        (let [[before after]
                              (swap-vals! !queries
                                          #(into {} (remove (comp outdated? key)) %))]
                          (doseq [[[grid-id :as query-key] running] before
                                  :when (not (contains? after query-key))]
                            (in-background "cancel" grid-id #(cancel! running)))))]
    ;; This runs on the program's thread, so queries come and go here in the order of
    ;; the events.
    (fn [{grid-id :grid/id :as event} program]
      (case (:type event)
        :data-grid/query-requested
        (let [query-key ((juxt :grid/id :purpose :group) event)
              !running (atom {})]
          (cancel-where! #(outdated? event %))
          (swap! !queries assoc query-key !running)
          (in-background
           "query" grid-id
           #(let [result (answer !running (get grids grid-id) (get scopes grid-id) event)]
              (swap! !queries (fn [queries]
                                (cond-> queries
                                  (identical? !running (get queries query-key))
                                  (dissoc query-key))))
              (when result
                (bp/submit-event! program
                                  (merge (select-keys event [:grid/id :purpose :group
                                                             :request/id])
                                         result))))))

        (:data-grid/group-opened :data-grid/group-closed)
        (cancel-where! #(outdated? event %))

        :pavlov.web.server/disconnected
        (cancel-where! (constantly true))

        nil)
      nil)))

(def ^:private text-type-names
  #{"text" "varchar" "char" "bpchar" "name" "character varying" "character"
    "nvarchar" "nchar" "varchar2" "nvarchar2" "tinytext" "mediumtext" "longtext"
    "ntext"})

(defn- column-type
  "What a column holds, whatever the database calls it."
  [jdbc-type type-name]
  (condp contains? jdbc-type
    #{Types/TINYINT Types/SMALLINT Types/INTEGER Types/BIGINT} :integer
    #{Types/DECIMAL Types/NUMERIC Types/REAL Types/FLOAT Types/DOUBLE} :decimal
    #{Types/CHAR Types/VARCHAR Types/LONGVARCHAR Types/NCHAR Types/NVARCHAR
      Types/LONGNVARCHAR}
    ;; PostgreSQL's driver says this of an enum too, but the database does not
    ;; compare one with a text.
    (if (contains? text-type-names (str/lower-case type-name)) :text :other)
    #{Types/BOOLEAN Types/BIT} :boolean
    #{Types/DATE} :date
    #{Types/TIMESTAMP Types/TIMESTAMP_WITH_TIMEZONE} :timestamp
    ;; DuckDB's large integers have no JDBC type.
    (if (contains? #{"HUGEINT" "UHUGEINT" "UBIGINT"} type-name)
      :integer
      :other)))

(defn source-columns
  "Return a map of column name to type for a grid's source: `:integer`, `:decimal`,
  `:text`, `:boolean`, `:date`, `:timestamp` or `:other`."
  [{:keys [datasource config] :as grid}]
  (jdbc/on-connection [connection datasource]
    ;; Run, and not only prepared, because DuckDB cannot describe a query before
    ;; it knows the types of its parameters.
    (with-open [^PreparedStatement statement
                (jdbc/prepare connection (sql/columns-query grid)
                              {:timeout (:timeout-seconds config)})
                ^ResultSet results (.executeQuery statement)]
      (let [metadata (.getMetaData results)]
        (into {}
              (map (fn [i]
                     [(.getColumnLabel metadata (int i))
                      (column-type (.getColumnType metadata (int i))
                                   (.getColumnTypeName metadata (int i)))]))
              (range 1 (inc (.getColumnCount metadata))))))))
