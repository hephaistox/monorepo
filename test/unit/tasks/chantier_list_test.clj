(ns tasks.chantier-list-test
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]
   [clojure.string        :as str]
   [clojure.test          :refer [deftest is testing]]
   [tasks.chantier        :as chantier]))

(defn- git
  [dir & args]
  (let [{:keys [ok? out err]}
        (apply ship/sh dir "git" "-c" "user.name=t" "-c" "user.email=t@example.org" args)]
    (when-not ok? (throw (ex-info err {:args args})))
    out))

(defn- clone!
  "A clone of a new repository, in `path` of `root`, on the branch `branch`, its work arriving on `target`."
  [root target branch & path]
  (let [hub (str (fs/create-temp-dir))
        dir (str (apply fs/path root path))]
    (fs/create-dirs (fs/parent dir))
    (git hub "init" "-q" "--bare" "-b" target)
    (git root "clone" "-q" hub dir)
    (git dir "checkout" "-q" "-B" target)
    (spit (str (fs/path dir "a")) "a")
    (git dir "add" "a")
    (git dir "commit" "-q" "-m" "first")
    (git dir "push" "-q" "origin" target)
    (git dir "checkout" "-q" "-b" branch)
    dir))

(defn- run
  [root]
  (let [printed (atom [])
        print! (fn [& texts] (swap! printed conj (str/join " " texts)) nil)]
    [(chantier/run (zipmap [:title :subtitle :normalln :errorln] (repeat print!)) root ["list"])
     (map #(str/replace % #" +" " ") @printed)]))

(deftest list-test
  (let [root (str (fs/create-temp-dir))
        declare! (fn [chantier projects]
                   (spit (str (fs/path root "chantiers" chantier "chantier.edn"))
                         (pr-str {:branch chantier
                                  :projects (into {}
                                                  (map (fn [p] [(symbol "com.github.hephaistox" p)
                                                                p]))
                                                  projects)})))]
    (testing "REQ-CHA-012: no chantier"
      (is (= [0 ["Chantiers" "None is open: bb chantier open"]] (run root))))
    (fs/create-dirs (fs/path root "resources"))
    (spit (str (fs/path root "resources/propagate.edn")) (pr-str {:target-branches {"app" "la"}}))
    (let [app (clone! root "la" "file" "chantiers" "file" "app")]
      (clone! root "main" "file" "chantiers" "file" "lib")
      (clone! root "main" "other" "chantiers" "other" "lib")
      (declare! "file" ["app" "lib"])
      (declare! "other" ["lib"])
      (spit (str (fs/path app "a")) "stashed")
      (git app "stash" "-q")
      (spit (str (fs/path app "a")) "b")
      (git app "commit" "-q" "-a" "-m" "work")
      (spit (str (fs/path app "new")) "")
      (testing
        "REQ-CHA-012: each project with what it has, or nothing, then those in several chantiers"
        (is (= [0
                ["Chantiers"
                 "file"
                 "app file - 1 to deliver, 1 not committed, 1 stashed"
                 "lib file - nothing"
                 "other"
                 "lib other - nothing"
                 "In several chantiers, the last one delivered will have to be rebased"
                 "lib file, other"]]
               (run root)))))
    (clone! root "main" "x" "chantiers" "other" "forgotten")
    (declare! "other" ["lib" "gone"])
    (fs/create-dirs (fs/path root "chantiers" "old" "lib"))
    (testing
      "REQ-CHA-012: a forgotten project, one not cloned, and a directory that is no chantier are told"
      (let [[code printed] (run root)]
        (is (= 1 code))
        (is (every? (set printed)
                    ["forgotten x - nothing - not declared in chantier.edn"
                     "gone not cloned"
                     "no chantier.edn"]))))
    (fs/delete-tree root)))
