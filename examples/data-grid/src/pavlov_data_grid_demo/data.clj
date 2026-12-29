(ns pavlov-data-grid-demo.data
  "Made-up data in DuckDB: a million rows of network telemetry, and a shop's orders."
  (:require [clojure.string :as str]
            [next.jdbc :as jdbc])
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

(def countries
  ["Canada" "Denmark" "France" "Germany" "Japan" "Mexico" "Norway" "Spain"])

(def order-statuses ["processing" "shipped" "delivered" "cancelled"])

(def categories ["Furniture" "Kitchen" "Lighting" "Textiles"])

(def ^:private create-shop
  "Also worked out from the numbers of the rows. Newer orders have higher numbers, and the
  newest are often not delivered yet."
  [(str "create table customers as
         select
           i::integer as id,
           ['Amber', 'Birch', 'Cobalt', 'Dune', 'Ember', 'Fern', 'Granite', 'Harbor',
            'Indigo', 'Juniper', 'Kestrel', 'Lantern', 'Maple', 'Nimbus', 'Opal', 'Prairie',
            'Quartz', 'Raven', 'Saffron', 'Timber'][i % 20 + 1]
             || ' ' ||
           ['Atelier', 'Books', 'Café', 'Collective', 'Design', 'Foundry', 'Gallery',
            'Gardens', 'Goods', 'Hotel', 'House', 'Inn', 'Interiors', 'Labs', 'Market',
            'Outfitters', 'Partners', 'Studio', 'Supply', 'Works'][i // 20 + 1] as name,
           ['" (str/join "', '" countries) "'][(hash(i) % " (count countries) " + 1)::integer]
             as country
         from range(400) as t(i)")
   "create table products as
      with things as (
        select unnest(['Armchair', 'Bench', 'Desk', 'Shelf', 'Kettle', 'Mug set', 'Teapot',
                       'Tray', 'Desk lamp', 'Floor lamp', 'Pendant', 'Blanket', 'Cushion',
                       'Rug']) as thing,
               unnest(['Furniture', 'Furniture', 'Furniture', 'Furniture', 'Kitchen',
                       'Kitchen', 'Kitchen', 'Kitchen', 'Lighting', 'Lighting', 'Lighting',
                       'Textiles', 'Textiles', 'Textiles']) as category,
               unnest([420, 260, 540, 180, 75, 48, 62, 35, 95, 160, 210, 85, 32, 240]) as price),
      lines as (
        select unnest(['Classic', 'Compact', 'Harbor', 'Nordic', 'Studio']) as line,
               unnest([1.0, 0.8, 1.15, 1.3, 1.6]) as factor)
      select (row_number() over (order by thing, line) - 1)::integer as id,
             line || ' ' || lower(thing) as name,
             category,
             (round(price * factor) - 0.05)::decimal(10, 2) as price
      from things cross join lines"
   "create table order_lines as
      select (100000 + i)::integer as order_id,
             n::integer as line_no,
             (hash(i, n) % 70)::integer as product_id,
             (hash(n, i) % 6 + 1)::integer as quantity
      from range(1, 100001) as t(i), range(1, 9) as u(n)
      where n <= hash(i) % 8 + 1"
   "create view order_details as
      select l.order_id, l.line_no, p.name as product, p.category,
             l.quantity, p.price as unit_price, l.quantity * p.price as amount
      from order_lines l
      join products p on p.id = l.product_id"
   "create table orders as
      select order_id as id,
             (hash(order_id, 1) % 400)::integer as customer_id,
             case when hash(order_id, 2) % 20 = 0 then 'cancelled'
                  when order_id - (hash(order_id, 3) % 9000)::integer > 196000 then 'processing'
                  when order_id - (hash(order_id, 3) % 9000)::integer > 193000 then 'shipped'
                  else 'delivered' end as status,
             date '2025-12-31' + ((order_id - 100000) * 180 // 100000)::integer as placed_on,
             sum(amount)::decimal(12, 2) as total
      from order_details
      group by order_id"])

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
      (doseq [statement (cons create-telemetry create-shop)]
        (jdbc/execute! datasource [statement]))
      datasource)))
