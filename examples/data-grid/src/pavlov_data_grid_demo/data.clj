(ns pavlov-data-grid-demo.data
  "A million rows of made-up network telemetry, in DuckDB."
  (:require [next.jdbc :as jdbc])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

(def row-count 1000000)

(def ^:private create-telemetry
  "Every value is worked out from the row's number, so each run has the same
  data."
  (str "create table telemetry as
        with numbers as (
          select i, hash(i) as h1, hash(i, 1) as h2, hash(i, 2) as h3
          from range(1, " (inc row-count) ") as t(i))
        select
          i::integer as id,
          printf('SYNTH-%07d', i) as node,
          ['us-east', 'us-west', 'eu-north', 'eu-central', 'ap-south', 'ap-east']
            [(h1 % 6 + 1)::integer] as region,
          case when h2 % 100 < 82 then 'nominal'
               when h2 % 100 < 96 then 'degraded'
               else 'critical' end as status,
          -- Some nodes do not answer.
          case when h3 % 50 <> 25 then round(2 + (h3 % 10000) / 80.0, 1) end as latency_ms,
          (h1 % 50000)::integer as packets,
          timestamp '2026-01-01 00:00:00'
            + to_seconds((h2 % 31536000)::bigint) as seen_at
        from numbers"))

(defn- temporary-database
  "The path of a new database, which is deleted when the JVM exits. DuckDB lets
  only one process open a file, and the browser tests run beside the
  development server, so each process needs its own."
  []
  (let [directory (.toFile (Files/createTempDirectory "data-grid-demo"
                                                      (make-array FileAttribute 0)))
        database (java.io.File. directory "demo.duckdb")]
    ;; Files are deleted in the reverse of this order.
    (doseq [file [directory database (java.io.File. directory "demo.duckdb.wal")]]
      (.deleteOnExit ^java.io.File file))
    (.getPath database)))

(defonce ^:private !open-connection
  ;; DuckDB closes the database when its last connection closes, and would load
  ;; it again for each query.
  (atom nil))

(defonce ^{:doc "The datasource. The first use creates the data."} datasource
  (delay
    (let [datasource (jdbc/get-datasource
                      {:jdbcUrl (str "jdbc:duckdb:" (temporary-database))})]
      (reset! !open-connection (jdbc/get-connection datasource))
      (jdbc/execute! datasource [create-telemetry])
      datasource)))
