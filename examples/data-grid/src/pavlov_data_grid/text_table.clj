(ns pavlov-data-grid.text-table
  "Rows as text for other programs, which are mostly spreadsheets: with commas for a file,
  and with tabs for the clipboard.

  The values are plain, and not as the cells show them: 1234.5, and not 1,234.50."
  (:require [clojure.string :as str]))

(defn- number-text
  [value]
  (cond
    ;; Java writes 1.0E10 for a large one.
    (and (float? value) (Double/isFinite (double value)))
    (.toPlainString (bigdec (str value)))

    (decimal? value) (.toPlainString ^BigDecimal value)
    :else (str value)))

(defn cell-text
  "A value as plain text. A spreadsheet runs text that starts like a formula, and the text
  may come from anyone, so that gets a quote in front."
  [value]
  (cond
    (nil? value) ""
    (number? value) (number-text value)
    ;; Java adds a fraction even to a whole second.
    (instance? java.sql.Timestamp value) (str/replace (str value) #"\.0$" "")
    :else (str/replace (str value) #"^(?=[=+\-@\t\r])" "'")))

(defn- quoted
  "Quote a text that has the separator, a quote or a line break in it."
  [text separator]
  (if (or (str/includes? text separator) (re-find #"[\"\r\n]" text))
    (str \" (str/replace text "\"" "\"\"") \")
    text))

(defn line
  "One line, with its end."
  [separator values]
  (str (str/join separator (map #(quoted (cell-text %) separator) values)) "\r\n"))

(defn rows->text
  "Rows for the clipboard, which are maps with the `columns`. There are no headings, so that
  they can go below rows that are there already."
  [columns rows]
  (str/join (map #(line "\t" (map % columns)) rows)))
