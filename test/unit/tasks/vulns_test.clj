(ns tasks.vulns-test
  (:require
   [babashka.fs  :as fs]
   [clojure.edn  :as edn]
   [clojure.test :refer [deftest is testing]]
   [tasks.vulns  :as sut]))

(deftest with-codox-test
  (testing
    "REQ-OTL-003: codox, that no file of the monorepo declares, is among the dependencies looked up"
    (let [app-dir (str (fs/create-temp-dir))]
      (spit (str (fs/path app-dir "bb.edn")) "{:deps {}}")
      (sut/with-codox app-dir
                      (fn [dir]
                        (is (= ["bb.edn" "deps.edn"] (sort (map fs/file-name (fs/list-dir dir)))))
                        (let [{:keys [deps aliases]} (edn/read-string
                                                      (slurp (str (fs/path dir "deps.edn"))))]
                          (is (nil? deps) "nothing is said delivered")
                          (is (contains? (get-in aliases [:codox :extra-deps]) 'codox/codox))))))))
