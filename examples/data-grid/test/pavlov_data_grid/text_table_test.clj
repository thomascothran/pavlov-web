(ns pavlov-data-grid.text-table-test
  (:require [clojure.test :refer [deftest is]]
            [pavlov-data-grid.text-table :as text-table])
  (:import (java.sql Timestamp)
           (java.time LocalDate)))

(deftest values-are-plain
  (is (= ["" "1234567" "12345678.5" "0.10" "NaN" "true" "2026-01-02" "2026-01-02 03:04:05"
          "2026-01-02 03:04:05.25" "a b"]
         (map text-table/cell-text
              [nil 1234567 1.23456785E7 0.10M ##NaN true (LocalDate/of 2026 1 2)
               (Timestamp/valueOf "2026-01-02 03:04:05")
               (Timestamp/valueOf "2026-01-02 03:04:05.25")
               "a b"]))))

(deftest a-text-is-never-a-formula
  (is (= ["'=1+1" "'+1" "'-1" "'@x" "'\tx" "a=1" "-1" "-1.5"]
         (map text-table/cell-text ["=1+1" "+1" "-1" "@x" "\tx" "a=1" -1 -1.5]))))

(deftest what-would-break-a-line-is-quoted
  (is (= "a,\"b,c\",\"say \"\"hi\"\"\",\"two\nlines\",d\te\r\n"
         (text-table/line "," ["a" "b,c" "say \"hi\"" "two\nlines" "d\te"])))
  (is (= "b,c\t\"d\te\"\r\n" (text-table/line "\t" ["b,c" "d\te"]))))
