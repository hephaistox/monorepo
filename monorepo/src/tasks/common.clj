(ns tasks.common
  "Shared by the monorepo tasks."
  (:require [auto-build.project.deps :as pd :refer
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

(def missing-dir-msg
  "Tells how to declare the directory of a dependency."
  "add its `:hephaistox/dir`, e.g. with `bb dirs <project>`")

(defn local-root
  "The `:local/root` of a dependency of `local-app-dir` whose directory is `dir`, both relative to the monorepo root."
  [local-app-dir dir]
  (str (fs/relativize (fs/absolutize local-app-dir) (fs/absolutize dir))))

(defn monorepo-deps
  "The hephaistox dependencies of the `deps.edn` of `local-app-dir`, with their `:dir` when they declare
  `:hephaistox/dir`."
  [local-app-dir printers]
  (-> (pd/read printers local-app-dir)
      :edn
      extract-paths-to-deps
      (flatten-deps local-app-dir)))
