(ns tasks.projects-test
  (:require
   [babashka.fs    :as fs]
   [clojure.test   :refer [deftest is testing]]
   [tasks.projects :as sut]))

(deftest print-repos-test
  (testing "REQ-VUE-001: the projects listed, the socle and the monorepo, none of them being cloned"
    (let [root (fs/create-temp-dir)
          printed (atom [])]
      (spit (str (fs/path root "projects.edn")) (pr-str {:projects ["lib" "app"]}))
      (sut/print-repos {:title identity
                        :normalln #(swap! printed conj %)}
                       root)
      (is (= ["app, auto-socle, lib, monorepo"] @printed))
      (is (= ["monorepo" "lib" "auto-socle"] (sut/all {:projects ["monorepo" "lib"]}))
          "One that is listed is told once")
      (fs/delete-tree root))))
