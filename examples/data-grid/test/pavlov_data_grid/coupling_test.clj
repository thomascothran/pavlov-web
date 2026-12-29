(ns pavlov-data-grid.coupling-test
  "Checks on the grid's source. See the rules in PLAN.md."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (clojure.lang LispReader$Resolver)
           (java.io PushbackReader)))

(def ^:private demo-prefix
  "The namespaces of the demo, which uses the grid, start with this."
  "pavlov-data-grid-demo")

(def ^:private leave-aliases
  "Read `::alias/name` without knowing the aliases of the file."
  (reify LispReader$Resolver
    (currentNS [_] 'unknown)
    (resolveClass [_ sym] sym)
    (resolveAlias [_ sym] sym)
    (resolveVar [_ sym] sym)))

(defn- read-forms
  [file]
  (with-open [reader (PushbackReader. (io/reader file))]
    (let [options {:read-cond :allow :features #{:clj :cljs} :eof ::end}]
      (binding [*read-eval* false
                *reader-resolver* leave-aliases]
        (into []
              (take-while (complement #{::end}))
              (repeatedly #(read options reader)))))))

(def ^:private source-directory
  ;; Found through a source file, because the tests have a directory of the same
  ;; name on the classpath.
  (.getParentFile (io/file (io/resource "pavlov_data_grid/grid.clj"))))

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
        [k event-type matcher]
        (concat (for [k [:wait-on :block]
                      :when (coll? (get node k))
                      event-type (get node k)]
                  [k event-type])
                (for [k [:wait-where :block-where :until-where]
                      :when (map? (get node k))
                      [event-type matcher] (get node k)]
                  [k event-type matcher]))
        :when (and (keyword? event-type)
                   (= "data-grid" (namespace event-type))
                   ;; A matcher that is not written out is taken to be right.
                   (or (nil? matcher)
                       (and (map? matcher) (not (contains? matcher :grid/id)))))]
    [k event-type]))

(deftest the-grid-needs-nothing-from-its-demo
  (is (contains? (set (map :file sources)) "core.cljc"))
  (doseq [{:keys [file forms]} sources
          required (required-namespaces forms)]
    (is (not (str/starts-with? required demo-prefix)) file)))

(deftest features-need-only-the-shared-functions
  (let [prefix "pavlov-data-grid."
        features (for [{[[_ns ns-name] :as forms] :forms} sources
                       :when (str/starts-with? (str ns-name) (str prefix "features."))]
                   [(str ns-name) (required-namespaces forms)])]
    (is (contains? (set (map first features)) "pavlov-data-grid.features.paging"))
    (doseq [[feature required] features]
      (is (empty? (remove #{"pavlov-data-grid.view"}
                          (filter #(str/starts-with? % prefix) required)))
          feature))))

(deftest bids-name-their-grid
  (testing "the check finds a bid that does not"
    (is (= [[:wait-on :data-grid/rows-loaded]
            [:wait-where :data-grid/page-shown]]
           (unscoped-bids '(b/step (fn [_ _]
                                     [nil {:wait-on #{:data-grid/rows-loaded}
                                           :wait-where {:data-grid/page-shown {:more? true}
                                                        :data-grid/page-failed {:grid/id id}}}]))))))
  (doseq [{:keys [file forms]} sources]
    (is (empty? (unscoped-bids forms)) file)))
