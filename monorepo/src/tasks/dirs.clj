(ns tasks.dirs
  "Declares the directory of the hephaistox dependencies of a target project, and of its hephaistox dependencies:
  each one without `:hephaistox/dir` gets the directory of its sibling repo, found by a search, written in its
  `deps.edn`."
  (:require [auto-build.project.cfg-mgt :refer
             [project-dir extract-project is-git-repo?]]
            [auto-build.project.deps :refer [update-deps-edn]]
            [babashka.fs :as fs]
            [clojure.set]
            [tasks.common :refer [local-root monorepo-deps sub-project-dirs]]
            [tasks.projects :refer [print-repos]]))

(defn search-dir
  "Searches, from the monorepo root `root`, the directory of the dependency `dep-alias`: the repo named after it
  (e.g. `auto_core` for `com.github.hephaistox/auto-core`), or a sub project of a repo (e.g.
  `auto_web/auto_web_cljc` for `com.github.hephaistox/auto-web-cljc`). Returns `{:dir :root}`, `:root` for a sub
  project, both relative to `root`; `nil` when none or several directories match."
  [root dep-alias]
  (let [name (-> dep-alias
                 extract-project
                 project-dir)
        candidates (concat (when (is-git-repo? (str (fs/path root name)))
                             [{:dir name}])
                           (for [sub (fs/glob root (str "*/" name))
                                 :when (fs/exists? (fs/path sub "deps.edn"))
                                 :let [repo (str (fs/relativize root
                                                                (fs/parent
                                                                  sub)))]
                                 :when (is-git-repo? (str (fs/path root repo)))]
                             {:dir repo, :root name}))]
    (when (= 1 (count candidates)) (first candidates))))

(defn fill-dirs
  "Writes the `:hephaistox/dir` (and `:hephaistox/root`) found by `search-dir` of each hephaistox dependency of
  `target-dir` lacking it, then of their own dependencies. A dependency whose directory isn't found is told."
  [{:keys [normalln errorln uri-str subtitle], :as printers} target-dir]
  (loop [[local-app-dir & rlocal-app-dirs] #{target-dir}
         done #{}]
    (when local-app-dir
      (subtitle "Scan app in directory" (uri-str local-app-dir))
      (let [deps (for [{:keys [dep-alias dep path dir], :as flat-dep}
                         (monorepo-deps local-app-dir printers)]
                   (if dir
                     flat-dep
                     (if-let [{found-dir :dir, :keys [root]}
                                (search-dir "." dep-alias)]
                       (let [declared (local-root local-app-dir found-dir)]
                         (normalln (format "`%s` is in %s%s"
                                           dep-alias
                                           (uri-str declared)
                                           (if root (str ", sub project " (uri-str root)) "")))
                         (update-deps-edn printers
                                          local-app-dir
                                          path
                                          (cond-> (assoc dep :hephaistox/dir declared)
                                            root (assoc :hephaistox/root root)))
                         (assoc flat-dep
                           :dir (str (fs/normalize (fs/path found-dir (or root ""))))))
                       (do (errorln (format
                                      "`%s`: no single sibling repo found, declare its `:hephaistox/dir` by hand"
                                      dep-alias))
                           flat-dep))))
            deps (doall deps)]
        (recur (clojure.set/difference (into #{}
                                             (concat rlocal-app-dirs
                                                     (keep :dir deps)
                                                     (sub-project-dirs local-app-dir printers)))
                                       (conj done local-app-dir))
               (conj done local-app-dir))))))

(defn run
  "Declares the directories of the dependencies of the target project, the first argument."
  [{:keys [errorln uri-str], :as printers} cli-args]
  (let [target-dir (project-dir (str (first cli-args)))]
    (if-not (is-git-repo? target-dir)
      (do (errorln "The target project"
                   (uri-str target-dir)
                   "is not a valid monorepo git repo")
          (print-repos printers))
      (fill-dirs printers target-dir))))
