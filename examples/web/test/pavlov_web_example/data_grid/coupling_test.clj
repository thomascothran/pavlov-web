(ns pavlov-web-example.data-grid.coupling-test
  "Checks on the grid's source. See the rules in data_grid/PLAN.md."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.io PushbackReader)))

(def ^:private grid-namespace "pavlov-web-example.data-grid.")

(defn- read-forms
  [file]
  (with-open [reader (PushbackReader. (io/reader file))]
    (let [options {:read-cond :allow :features #{:clj :cljs} :eof ::end}]
      (binding [*read-eval* false]
        (into []
              (take-while (complement #{::end}))
              (repeatedly #(read options reader)))))))

(def ^:private source-directory
  ;; Found through a source file, because the tests have a directory of the same
  ;; name on the classpath.
  (.getParentFile (io/file (io/resource "pavlov_web_example/data_grid/grid.clj"))))

(def ^:private sources
  (for [file (file-seq source-directory)
        :when (re-find #"\.clj[cs]?$" (.getName ^java.io.File file))]
    {:file (.getName ^java.io.File file)
     :forms (read-forms file)}))

(defn- required-namespaces
  [[ns-form]]
  (for [clause ns-form
        :when (and (seq? clause) (= :require (first clause)))
        spec (rest clause)]
    (str (if (vector? spec) (first spec) spec))))

(defn- unscoped-bids
  "The bids in `form` that name a grid's event without its grid ID. They would
  match the events of every grid on the page."
  [form]
  (for [node (tree-seq coll? seq form)
        :when (map? node)
        k [:wait-on :block]
        event-type (when (coll? (get node k)) (get node k))
        :when (and (keyword? event-type)
                   (= "data-grid" (namespace event-type)))]
    [k event-type]))

(deftest the-grid-needs-nothing-from-the-example-app
  (is (contains? (set (map :file sources)) "core.cljc"))
  (doseq [{:keys [file forms]} sources
          required (required-namespaces forms)
          :when (str/starts-with? required "pavlov-web-example.")]
    (is (str/starts-with? required grid-namespace) file)))

(deftest bids-name-their-grid
  (testing "the check finds a bid that does not"
    (is (= [[:wait-on :data-grid/rows-loaded]]
           (unscoped-bids '(b/step (fn [_ _] [nil {:wait-on #{:data-grid/rows-loaded}}]))))))
  (doseq [{:keys [file forms]} sources]
    (is (empty? (unscoped-bids forms)) file)))
