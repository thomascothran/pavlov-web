(ns pavlov-web-example.sign-up.handlers
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(def shell-resource "pavlov_web_example/sign_up/shell.html")

(defn sign-up-shell
  [request]
  (let [body (slurp (io/resource shell-resource))]
    {:status 200
     :headers {"content-type" "text/html; charset=utf-8"}
     :body (if (= :squint (:pavlov/compiler request))
             (str/replace body
                          "<script src=\"/js/main.js\"></script>"
                          "<script type=\"module\" src=\"/js-squint/main.js\"></script>")
             body)}))

(defn save-submission
  "Reply with a summary of the form. This example does not store it."
  [{{:keys [email newsletter topic plan]} :body-params}]
  {:status 201
   :body {:message (str email " joined the " plan " plan."
                        " Topics: " (if (seq topic) (str/join ", " topic) "none") "."
                        " Newsletter: " (if (seq newsletter) "yes" "no") ".")}})
