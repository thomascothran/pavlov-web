(ns pavlov-data-grid.databases
  "The databases to test with. PostgreSQL is one of them when PG_TEST_URL has a
  JDBC URL. Each use gets a new, empty database or schema."
  (:require [clojure.string :as str]
            [clojure.test :refer [testing]]
            [next.jdbc :as jdbc])
  (:import (java.time LocalDate LocalDateTime)))

(def readings
  "The rows of the table `readings`. Values repeat, and some are empty, so that
  the order of a page depends on every column that it is sorted by."
  (vec (for [i (range 1 61)]
         {:id i
          :name (nth ["alpha" "Beta" "50%" "a_b" "it's" "50!"] (mod (* 5 i) 6))
          :region (nth [nil "east" "west" "north"] (mod i 4))
          :amount (when (pos? (mod i 5)) (- (mod (* i 13) 17) 4))
          :price (when (pos? (mod i 7)) (/ (bigdec (mod (* i 11) 23)) 4M))
          :day (when (pos? (mod i 6)) (.plusDays (LocalDate/of 2026 2 25) (mod i 9)))
          :at (.plusMinutes (LocalDateTime/of 2026 1 31 23 30) (* 20 (mod (* 7 i) 11)))
          :ok (nth [nil true false] (mod i 3))
          :mood (nth ["calm" "tense"] (mod i 2))})))

(defn- literal
  [value]
  (cond
    (nil? value) "null"
    (or (number? value) (boolean? value)) (str value)
    :else (str "'" (str/replace (str value) "'" "''") "'")))

(def ^:private create-things
  ["create table things as
    select i as id, 'thing ' || i as thing_name
    from generate_series(1, 120) as t(i)"])

(def ^:private create-readings
  [["create type mood as enum ('calm', 'tense')"]
   ["create table readings (id integer primary key, name varchar, region text,
       amount integer, price numeric(9, 2), day date, taken_at timestamp, ok boolean,
       mood mood)"]
   [(str "insert into readings values "
         (str/join ", " (for [row readings]
                          (str "("
                               (str/join ", " (map (comp literal row)
                                                   [:id :name :region :amount :price
                                                    :day :at :ok :mood]))
                               ")"))))]])

(defn- create-tables! [connectable]
  (doseq [statement (cons create-things create-readings)]
    (jdbc/execute! connectable statement)))

(defn- unique-name []
  (str "data_grid_" (subs (str (random-uuid)) 0 8)))

(defn- with-duckdb
  [f]
  (let [datasource (jdbc/get-datasource
                    {:jdbcUrl (str "jdbc:duckdb:memory:" (unique-name))})]
    ;; The database is gone when its last connection closes.
    (with-open [connection (jdbc/get-connection datasource)]
      (create-tables! connection)
      (f datasource))))

(defn- with-postgresql
  [url f]
  (let [schema (unique-name)
        datasource (jdbc/get-datasource {:jdbcUrl url :currentSchema schema})]
    (jdbc/execute! {:jdbcUrl url} [(str "create schema " schema)])
    (try
      (create-tables! datasource)
      (f datasource)
      (finally
        ;; A query that a test left running would hold this up for ever.
        (jdbc/execute! {:jdbcUrl url} [(str "set lock_timeout = '10s';"
                                            "drop schema " schema " cascade")])))))

(defn with-each
  "Call `f` with a datasource for each database. It has the table `things`, with
  the columns `id`, 1 to 120, and `thing_name`, and the table `readings`."
  [f]
  (testing "DuckDB"
    (with-duckdb f))
  (when-let [url (System/getenv "PG_TEST_URL")]
    (testing "PostgreSQL"
      (with-postgresql url f))))
