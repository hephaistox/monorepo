(ns tasks.chantier-clojure-test
  (:require
   [auto-build.project.chantier :as build-chantier]
   [babashka.fs                 :as fs]
   [clojure.edn                 :as edn]
   [clojure.test                :refer [deftest is testing]]
   [tasks.chantier-clojure      :as sut]))

(deftest command-test
  (let [core 'com.github.hephaistox/auto-core
        local "-M:cider/nrepl:chantier"
        asked ["-Sdeps"
               (pr-str {:deps {'nrepl/nrepl {:mvn/version "1"}}
                        :aliases {:cider/nrepl {:main-opts ["-m" "nrepl.cmdline"]}}})
               "-M:cider/nrepl"
               "--port"
               "1"]
        in-chantier (fn [_ [clojure & more]]
                      (into [clojure
                             "-Sdeps"
                             (pr-str {:aliases {:chantier {:override-deps {core {:local/root
                                                                                 "/c"}}}}})
                             local]
                            (rest more)))]
    (testing "REQ-CHA-021: what CIDER asks is kept, the clones of the chantier are added"
      (with-redefs [build-chantier/clojure-cmd in-chantier]
        (let [[clojure option deps & more] (sut/command "." asked)]
          (is (= ["clojure" "-Sdeps" [local "--port" "1"]] [clojure option more]))
          (is (= {:deps {'nrepl/nrepl {:mvn/version "1"}}
                  :aliases {:cider/nrepl {:main-opts ["-m" "nrepl.cmdline"]}
                            :chantier {:override-deps {core {:local/root "/c"}}}}}
                 (edn/read-string deps))))
        (is (= ["clojure" "-Sdeps"] (take 2 (sut/command "." ["-M:dev"]))))
        (is (= ["clojure" "-Spath"] (sut/command "." ["-Spath"])) "no program is started")))
    (testing "REQ-CHA-021: out of a chantier, the command is the one asked"
      (is (= (into ["clojure"] asked) (sut/command (str (fs/create-temp-dir)) asked))))))
