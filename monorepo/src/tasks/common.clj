(ns tasks.common
  "Shared by the monorepo tasks."
  (:require [auto-build.project.cfg-mgt :refer [extract-project project-dir]]
            [auto-build.project.deps :as pd :refer
             [extract-paths-to-deps flatten-deps]]
            [babashka.fs :as fs]))

(def local-deps-repo (atom {}))

(defn retrieve-local-git
  [prj-dir retriever]
  (if-let [prj-deps (get @local-deps-repo prj-dir)]
    prj-deps
    (when-let [prj-data (retriever prj-dir)]
      (swap! local-deps-repo assoc prj-dir prj-data)
      prj-data)))

(defn sibling-dir
  "The directory of the sibling repo of the dependency `dep-alias`, named after it (e.g. `auto_core` for
  `com.github.hephaistox/auto-core`), relative to the monorepo root; `nil` if there is no such directory."
  [dep-alias]
  (let [dir (-> dep-alias
                extract-project
                project-dir)]
    (when (fs/directory? dir) dir)))

(defn with-dir
  "`flat-dep` (as returned by `flatten-deps`) with its `:dir`: the declared one, otherwise its sibling repo."
  [{:keys [dir dep-alias], :as flat-dep}]
  (cond-> flat-dep
    (nil? dir) (assoc :dir (sibling-dir dep-alias))))

(defn local-root
  "The `:local/root` of a dependency of `local-app-dir` whose directory is `dir`, both relative to the monorepo root."
  [local-app-dir dir]
  (str (fs/relativize (fs/absolutize local-app-dir) (fs/absolutize dir))))

(defn monorepo-deps
  "The hephaistox dependencies of the `deps.edn` of `local-app-dir`, each with its `:dir` (see `with-dir`)."
  [local-app-dir printers]
  (->> (-> (pd/read printers local-app-dir)
           :edn
           extract-paths-to-deps
           (flatten-deps local-app-dir))
       (mapv with-dir)))
