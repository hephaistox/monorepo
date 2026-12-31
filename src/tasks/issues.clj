(ns tasks.issues
  "Shows on GitHub which issues are started or done, for every project here, from the commits not delivered yet: `bb la`
  does it for the work it delivers, but a work kept on the computer is not seen before."
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
   [tasks.progress          :as progress]
   [tasks.propagate         :as propagate]))

(defn projects
  "The projects cloned in `root`, itself included, as `[dir branch]`, the branch being the one their work arrives on, from the
  `config` of `bb propagate`."
  [root config]
  (conj (vec (for [repo (conj (vec (:projects config)) progress/socle)
                   :let [dir (str (fs/path root repo))]
                   :when (fs/exists? (fs/path dir ".git"))]
               [dir (propagate/target-branch config repo)]))
        [(str root) "main"]))

(defn run
  "Updates the issues of each project in `root`, one after the other: GitHub slows down who writes too fast. Returns an exit
  code; what could not be done is told."
  [{:keys [title]
    :as printers}
   root]
  (title "Issues started, and done but not delivered")
  (doseq [[dir branch] (projects root (propagate/read-config root))
          :let [git (partial ship/sh dir "git")]]
    (git "fetch" "-q" "origin")
    (build-issues/refresh! printers (partial ship/gh dir) git (str "origin/" branch)))
  0)
