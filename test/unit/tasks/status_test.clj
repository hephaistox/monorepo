(ns tasks.status-test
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

(defn- project!
  "The project `repo` in `dir`, with its `files` committed. Returns the commit."
  [dir repo files]
  (let [d (str (fs/path dir repo))]
    (fs/create-dirs d)
    (git d "init" "-q" "-b" "main")
    (doseq [[f content] files]
      (fs/create-dirs (fs/parent (fs/path d f)))
      (spit (str (fs/path d f)) (pr-str content)))
    (git d "add" "-A")
    (git d "commit" "-q" "-m" "first")
    (git d "update-ref" "refs/remotes/origin/main" "HEAD")
    (git d "rev-parse" "HEAD")))

(deftest status-test
  (testing
    "REQ-VUE-002: what is not committed, the pins that are not the commits of the chantier, sub projects included, and what is taken from a directory"
    (let [root (str (fs/create-temp-dir))
          dir (fs/path root "chantiers" "file")
          lib (fn [n] (symbol "com.github.hephaistox" n))
          old (apply str (repeat 40 "a"))
          tool (project! dir "tool" {"deps.edn" {}})
          core (project! dir
                         "core"
                         {"deps.edn" {}
                          "bb.edn" {:deps {(lib "tool") {:git/sha tool}}}})
          _ (project! dir
                      "app"
                      {"deps.edn" {:deps {(lib "app-sub") {:local/root "sub"}
                                          (lib "tool") {:local/root "../tool"}
                                          ;; out of the chantier: nothing to compare it to
                                          (lib "other") {:git/sha old}}}
                       "sub/deps.edn" {:deps {(lib "core") {:git/sha old}}}})
          printed (atom [])
          print! (fn [& texts] (swap! printed conj (str/join " " texts)) nil)]
      (spit (str (fs/path dir "app" "new.txt")) "")
      (spit (str (fs/path dir "chantier.edn"))
            (pr-str {:projects {(lib "app") "app"
                                (lib "core") "core"
                                (lib "tool") "tool"}}))
      (is (= 0
             (chantier/run
              (assoc (zipmap [:title :subtitle :normalln :errorln] (repeat print!)) :uri-str str)
              root
              ["status" "file"])))
      (is (= ["Status of the chantier file"
              "app"
              "main - 1 not committed"
              "?? new.txt"
              (str "com.github.hephaistox/core pinned at aaaaaaa, core is at " (subs core 0 7))
              "com.github.hephaistox/tool taken from a directory"
              "core"
              "main - nothing"
              "tool"
              "main - nothing"]
             (remove #(str/includes? % "Impossible to load") @printed)))
      (fs/delete-tree root))))
