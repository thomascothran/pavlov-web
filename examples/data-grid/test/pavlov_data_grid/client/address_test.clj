(ns pavlov-data-grid.client.address-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [pavlov-data-grid.client.address :as address]))

(def ^:private views
  {"orders" [["sort" "total.desc"]
             ["filter.name.contains" "a&b=c#d%é+ \"'"]
             ["filter.total.between" ""]
             ["filter.total.between" "9"]]
   "order-lines" [["page" "3"]]})

(deftest a-view-survives-in-the-address
  (let [grid-ids ["orders" "order-lines"]
        fragment (address/views->fragment grid-ids views)]
    (is (str/starts-with? fragment "orders.sort=total.desc&orders.filter.name.contains=a%26b"))
    (is (str/ends-with? fragment "&order-lines.page=3"))
    (is (= views (address/fragment->views grid-ids fragment))))
  (testing "a default view needs no address"
    (is (= "" (address/views->fragment ["orders"] {"orders" []})))))

(deftest anything-can-be-in-an-address
  (doseq [fragment ["" "section-2" "&&=&" "orders" "orders." "other.page=2"
                    "orders.page=%zz" "orders.%zz=1"]]
    (is (= {"orders" []} (address/fragment->views ["orders"] fragment)) fragment))
  (is (= {"orders" [["page" "2=3"] ["" "x"]]}
         (address/fragment->views ["orders"] "orders.page=2=3&section&orders.=x")))
  (testing "one that is too long is ignored"
    (is (= {"orders" []}
           (address/fragment->views ["orders"] (str "orders.page=2&orders.x="
                                                    (apply str (repeat 8000 "x"))))))))
