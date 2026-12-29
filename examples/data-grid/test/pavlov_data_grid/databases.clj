(ns pavlov-data-grid.databases
  "The databases to test with. PostgreSQL is one of them when PG_TEST_URL has a
  JDBC URL. Each use gets a new, empty database or schema."
  (:require [clojure.test :refer [testing]]
            [next.jdbc :as jdbc]))

(def ^:private create-things
  ["create table things as
    select i as id, 'thing ' || i as thing_name
    from generate_series(1, 120) as t(i)"])

(defn- unique-name []
  (str "data_grid_" (subs (str (random-uuid)) 0 8)))

(defn- with-duckdb
  [f]
  (let [datasource (jdbc/get-datasource
                    {:jdbcUrl (str "jdbc:duckdb:memory:" (unique-name))})]
    ;; The database is gone when its last connection closes.
    (with-open [connection (jdbc/get-connection datasource)]
      (jdbc/execute! connection create-things)
      (f datasource))))

(defn- with-postgresql
  [url f]
  (let [schema (unique-name)
        datasource (jdbc/get-datasource {:jdbcUrl url :currentSchema schema})]
    (jdbc/execute! {:jdbcUrl url} [(str "create schema " schema)])
    (try
      (jdbc/execute! datasource create-things)
      (f datasource)
      (finally
        ;; A query that a test left running would hold this up for ever.
        (jdbc/execute! {:jdbcUrl url} [(str "set lock_timeout = '10s';"
                                            "drop schema " schema " cascade")])))))

(defn with-each
  "Call `f` with a datasource for each database. It has the table `things`, with
  the columns `id`, 1 to 120, and `thing_name`."
  [f]
  (testing "DuckDB"
    (with-duckdb f))
  (when-let [url (System/getenv "PG_TEST_URL")]
    (testing "PostgreSQL"
      (with-postgresql url f))))
