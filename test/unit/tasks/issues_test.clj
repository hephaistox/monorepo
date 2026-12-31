(ns tasks.issues-test
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
   [clojure.test            :refer [deftest is testing]]
   [tasks.issues            :as sut]
   [tasks.propagate         :as propagate]))

(deftest run-test
  (testing
    "REQ-VUE-005: each project cloned here, from the branch its work arrives on, and the monorepo"
    (let [root (str (fs/create-temp-dir))
          asked (atom [])]
      (doseq [d ["lib" "site" "auto-socle"]] (fs/create-dirs (fs/path root d ".git")))
      (with-redefs [propagate/read-config (constantly {:projects ["lib" "site" "absent"]
                                                       :sites ["site"]})
                    propagate/target-branch (fn [_ repo] (if (= "site" repo) "la" "main"))
                    ship/sh (constantly {:ok? true
                                         :out ""})
                    build-issues/refresh! (fn [_ _ _ base] (swap! asked conj base))]
        (is (= [(str (fs/path root "lib"))
                (str (fs/path root "site"))
                (str (fs/path root "auto-socle"))
                root]
               (map first (sut/projects root (propagate/read-config root)))))
        (is (= 0 (sut/run {:title (fn [& _])} root)))
        (is (= ["origin/main" "origin/la" "origin/main" "origin/main"] @asked)))
      (fs/delete-tree root))))
