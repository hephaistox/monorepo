(ns tasks.common
  "Shared by the monorepo tasks."
  (:require
   [auto-build.project.deps :as    pd
                            :refer [extract-paths-to-deps flatten-deps]]
   [auto-build.tasks.socle  :as build-socle]
   [babashka.fs             :as fs]
   [clojure.java.io         :as io]
   [clojure.string          :as str]))

(def auto-build-dir
  "The directory of the auto-build the tasks run on: the checkout babashka makes of the commit `bb.edn` pins."
  (->> (io/resource "auto_build/tasks/copy.clj")
       io/file
       fs/canonicalize
       ;; tasks, auto_build, src, then the repository
       (iterate fs/parent)
       (drop 4)
       first
       str))

(def ^:private local-deps-repo "Cache of local repos used to limit git usage." (atom {}))

(defn retrieve-local-git
  "What `retriever` reads in `prj-dir`, read once."
  [prj-dir retriever]
  (if-let [prj-deps (get @local-deps-repo prj-dir)]
    prj-deps
    (when-let [prj-data (retriever prj-dir)]
      (swap! local-deps-repo assoc prj-dir prj-data)
      prj-data)))

(defn- git-lines
  "The lines, blank ones aside, git prints for `args` in `dir`, `nil` when it fails."
  [dir args]
  (some->> (build-socle/git-lines args dir)
           (remove str/blank?)
           vec))

(def pin-files
  "The files the monorepo tasks rewrite themselves: a change there is a pin, not a change of the project."
  #{"deps.edn" "bb.edn"})

(defn modified?
  "Has the git repo holding `dir` a change, staged or not, or an untracked file, besides its [[pin-files]]? `true` when
  it can't be read."
  [dir]
  (if-let [lines (git-lines dir ["status" "--porcelain"])]
    (boolean (some (fn [line]
                     (let [path (-> (subs line 3)
                                    (str/split #" -> ")
                                    last
                                    (str/replace #"^\"|\"$" ""))]
                       (not (pin-files (str (fs/file-name path))))))
                   lines))
    true))

(defn pushed?
  "Is the current commit of the git repo holding `dir` on one of its remote branches, as far as the remote refs known
  locally tell (`git fetch` refreshes them)? `false` when it can't be read."
  [dir]
  (boolean
   (seq (git-lines dir ["for-each-ref" "--contains" "HEAD" "--format=%(refname)" "refs/remotes"]))))

(def missing-dir-msg
  "Tells how to declare the directory of a dependency."
  "add its `:hephaistox/dir` in `deps.edn`, e.g. `\"../auto_core\"`")

(defn local-root
  "The `:local/root` of a dependency of `local-app-dir` whose directory is `dir`, both relative to the monorepo root."
  [local-app-dir dir]
  (str (fs/relativize (fs/absolutize local-app-dir) (fs/absolutize dir))))

(defn- repo-root
  "The canonical directory of the git repo holding `dir`: the nearest one, itself or a parent, with a `.git`."
  [dir]
  (loop [d (fs/absolutize dir)]
    (cond
      (nil? d) nil
      (fs/exists? (fs/path d ".git")) (str (fs/canonicalize d))
      :else (recur (fs/parent d)))))

(defn sub-project-dep?
  "Is `dep` of `local-app-dir` a `:local/root` that stays in the git repo of `local-app-dir`, as a sub project
  taking a sibling sub project (`auto_web_clj` taking `../auto_web_cljc`)? Such a dep is part of the repo, not a
  monorepo dependency: it is never pinned."
  [local-app-dir dep]
  (when-let [local-root (:local/root dep)]
    (when-let [root (repo-root local-app-dir)]
      (str/starts-with? (str (fs/canonicalize (fs/path local-app-dir local-root)))
                        (str root "/")))))

(defn- hephaistox-deps
  "All the hephaistox dependencies of the `deps.edn` of `local-app-dir`, sub projects included."
  [local-app-dir printers]
  (-> (pd/read printers local-app-dir)
      :edn
      extract-paths-to-deps
      (flatten-deps local-app-dir)))

(defn monorepo-deps
  "The hephaistox dependencies of the `deps.edn` of `local-app-dir`, with their `:dir` when they declare
  `:hephaistox/dir`. A sub project of the same repo (see [[sub-project-dep?]]) is not one."
  [local-app-dir printers]
  (->> (hephaistox-deps local-app-dir printers)
       (remove #(sub-project-dep? local-app-dir (:dep %)))
       vec))

(defn sub-project-dirs
  "The directories of the sub projects `local-app-dir` takes from its own repo (see [[sub-project-dep?]]): never
  pinned, but scanned, as their own dependencies are (`auto_web` taking `auto_web_clj`, which takes `auto-core`)."
  [local-app-dir printers]
  (->> (hephaistox-deps local-app-dir printers)
       (filter #(sub-project-dep? local-app-dir (:dep %)))
       (map #(str (fs/normalize (fs/path local-app-dir (get-in % [:dep :local/root])))))
       distinct
       vec))
