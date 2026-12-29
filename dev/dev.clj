(ns dev
  (:require [cider.piggieback :as p]
            [cljs.repl.browser :as b]
            [nrepl.server :as nrepl]
            [pavlov-data-grid-demo.app :as data-grid-app]
            [pavlov-web-example.app :as web-app]
            [portal.api :as portal]
            [shadow.cljs.devtools.api :as shadow]
            [shadow.cljs.devtools.server :as server]
            [shadow.cljs.devtools.server.nrepl :as shadow-nrepl]))

;; Ports differ from the pavlov repo so both can run at once:
;; nREPL 9908 (pavlov 9898), web app 5080 (pavlov 4980), data grid 5081,
;; shadow-cljs UI 9640 (pavlov 9630, set in shadow-cljs.edn).
(def nrepl-port 9908)

(defonce !nrepl-server
  (atom nil))

(defn start-nrepl!
  ([] (start-nrepl! {:port nrepl-port}))
  ([{:keys [port]}]
   (spit ".nrepl-port" port)
   (reset! !nrepl-server
           (nrepl/start-server
            :handler (nrepl/default-handler #'shadow-nrepl/middleware #'p/wrap-cljs-repl)
            :port port))
   (println "nrepl started on port " port)
   :ok))

(defn shadow-go!
  []
  (server/start!)
  (shadow/watch :test)
  (shadow/watch :web-browser-only))

(defn web-go!
  []
  (web-app/start! {:hot-reload true})
  (println (str "example app: http://localhost:" web-app/default-port))
  (data-grid-app/start! {:hot-reload true})
  (println (str "data grid: http://localhost:" data-grid-app/default-port)))

(defn go!
  [& _]
  (start-nrepl!)
  (shadow-go!)
  (web-go!)
  @(promise))

(comment
  (shadow/repl :test)
  (shadow/repl :web-browser-only))

(comment
  ;; In conjure, use ConjurePiggieback and the following
  ;; :ConjurePiggieback (cljs.repl.browser/repl-env)
  (p/cljs-repl (b/repl-env))
  :cljs/quit)

(comment
  (do
    (def p (portal/open))
    (add-tap #'portal/submit)))
