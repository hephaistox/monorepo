(ns tasks.clones-test
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]
   [clojure.string        :as str]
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

(deftest update-root-test
  (testing "REQ-CHA-009: the root is moved to the commit delivered, unless it is elsewhere"
    (let [tmp (str (fs/create-temp-dir))
          at (fn [d] (str (fs/path tmp d)))
          head #(git (at %) "rev-parse" "HEAD")
          deliver! (fn [message]
                     (git (at "work") "commit" "-q" "--allow-empty" "-m" message)
                     (git (at "work") "push" "-q" "origin" "HEAD:main"))
          told (atom [])
          update! #(sut/update-root! {:normalln (fn [& _])
                                      :errorln (fn [& texts] (swap! told conj (first texts)))}
                                     (at "root"))]
      (git tmp "init" "-q" "--bare" "-b" "main" "hub")
      (git tmp "clone" "-q" "hub" "work")
      (deliver! "first")
      (git tmp "clone" "-q" "hub" "root")
      (deliver! "second")
      (update!)
      (is (= (head "work") (head "root")))
      (is (empty? @told))
      (git (at "root") "switch" "-q" "-c" "other")
      (deliver! "third")
      (update!)
      (is (not= (head "work") (head "root")))
      (is (str/includes? (first @told) "not on `main`"))
      (fs/delete-tree tmp))))
