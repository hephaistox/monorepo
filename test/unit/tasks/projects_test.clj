(ns tasks.projects-test
  (:require
   [babashka.fs    :as fs]
   [clojure.test   :refer [deftest is testing]]
   [tasks.projects :as sut]))

(deftest print-repos-test
  (testing "REQ-VUE-001: the projects listed, the socle and the monorepo, none of them being cloned"
    (let [root (fs/create-temp-dir)
          printed (atom [])]
      (fs/create-dirs (fs/path root "resources"))
      (spit (str (fs/path root "resources/propagate.edn")) (pr-str {:projects ["lib" "app"]}))
      (sut/print-repos {:title identity
                        :normalln #(swap! printed conj %)}
                       root)
      (is (= ["app, auto-socle, lib, monorepo"] @printed))
      (fs/delete-tree root))))
