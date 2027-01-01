(ns tasks.clones-test
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]
   [clojure.test          :refer [deftest is testing]]
   [tasks.clones          :as sut]
   [tasks.progress        :as progress]))

(defn- git
  [dir & args]
  (let [{:keys [ok? out err]}
        (apply ship/sh dir "git" "-c" "user.name=t" "-c" "user.email=t@example.org" args)]
    (when-not ok? (throw (ex-info err {:args args})))
    out))

(deftest works-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        hub (str (fs/path tmp "lib-core.git"))
        chantier (fs/path root "chantiers" "file")
        dir (fs/path chantier "lib_core")]
    (fs/create-dirs root)
    (git tmp "init" "-q" "--bare" "-b" "main" hub)
    (git tmp "clone" "-q" hub "first")
    (git (fs/path tmp "first") "commit" "-q" "--allow-empty" "-m" "first")
    (git (fs/path tmp "first") "push" "-q" "origin" "HEAD:main")
    (with-redefs [sut/address (constantly hub)]
      (testing "REQ-VUE-008: cloned on a branch of GitHub, nil when there is none"
        (is (= (str dir) (sut/clone! root "lib_core" "main" dir)))
        (is (nil? (sut/clone! root "lib_core" "absent" (fs/path tmp "absent"))))))
    (testing "only an open chantier counts"
      (is (empty? (sut/works root)))
      (spit (str (fs/path chantier "chantier.edn")) "{}")
      (is (= [{:chantier "file"
               :repo "lib_core"
               :dir (str dir)}]
             (sut/works root))))
    (testing "REQ-VUE-007: what each chantier has to deliver"
      (is (= [0] (map :commits (progress/works-of (sut/works root) "lib_core" "main"))))
      (git dir "commit" "-q" "--allow-empty" "-m" "work")
      (is (= [["file" 1 (git dir "rev-parse" "HEAD")]]
             (map (juxt :chantier :commits :head)
                  (progress/works-of (sut/works root) "lib_core" "main"))))
      (is (empty? (progress/works-of (sut/works root) "other" "main"))))
    (testing "the monorepo itself is one"
      (git root "init" "-q")
      (is (= ["lib_core" "monorepo"] (map :repo (sut/works root)))))
    (fs/delete-tree tmp)))
