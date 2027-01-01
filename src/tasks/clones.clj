(ns tasks.clones
  "Where the projects are: on GitHub, cloned for the time of a command, and in the chantiers, where the work under way is. None is
  kept in the monorepo."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [auto-build.tasks.ship       :as ship]
   [babashka.fs                 :as fs]
   [clojure.string              :as str]))

(def organization "The owner of the repositories on GitHub." "hephaistox")

(def monorepo "The project of the monorepo itself." "monorepo")

(def directory "Where the chantiers are, in the monorepo." "chantiers")

(defn repository-name
  "The name on GitHub of the project in the directory `repo`, which has no `-` in some: `auto-build` is in `auto_build`."
  [repo]
  (str/replace repo "_" "-"))

(defn address
  "Where the `repository` is cloned from, by ssh."
  [repository]
  (str "git@github.com:" organization "/" repository ".git"))

(defn clone!
  "Clones the project `repo` in `dir`, on its `branch`, from the monorepo in `root`; `options` are those of `git clone`.
  Returns `dir`, `nil` when it can't be: no such branch, or GitHub does not answer."
  [root repo branch dir & options]
  (fs/create-dirs (fs/parent dir))
  (when (:ok? (apply ship/sh
                     root
                     "git"
                     "clone"
                     "-q"
                     "--branch"
                     branch
                     (concat options [(address (repository-name repo)) (str dir)])))
    (str dir)))

(def light
  "The options of [[clone!]] to read a few files of the last commit: no file is written, and the big ones, images and fonts, are not
  asked for."
  ["--depth" "1" "--no-checkout" "--filter=blob:limit=100k"])

(defn chantier-dir
  "The directory of the `chantier` open in `root`, `nil` when there is none of this name."
  [root chantier]
  (when-not (or (str/blank? chantier) (str/includes? chantier "/"))
    (let [dir (fs/path root directory chantier)]
      (when (fs/exists? (fs/path dir build-chantier/filename)) (str dir)))))

(defn chantiers
  "The names of the chantiers open in `root`, sorted."
  [root]
  (let [dir (fs/path root directory)]
    (->> (when (fs/exists? dir) (fs/list-dir dir))
         (map (comp str fs/file-name))
         (filter (partial chantier-dir root))
         sort)))

(defn works
  "The clones where work is done: those of every chantier open in `root`, `{:chantier :repo :dir}`, and `root` itself, without
  `:chantier`, for the work on the monorepo."
  [root]
  (let [git? #(fs/exists? (fs/path % ".git"))]
    (concat (for [chantier (chantiers root)
                  dir (sort (fs/list-dir (chantier-dir root chantier)))
                  :when (git? dir)]
              {:chantier chantier
               :repo (str (fs/file-name dir))
               :dir (str dir)})
            (when (git? root)
              [{:repo monorepo
                :dir (str root)}]))))

(defn update-root!
  "Moves `root`, where the commands run, to the commit of `main` just delivered. One on another branch, or that git refuses to move, is
  left as it is, and told."
  [{:keys [normalln errorln]} root]
  (when (fs/exists? (fs/path root ".git"))
    (let [git (fn [& args] (apply ship/sh root "git" args))]
      (if (and (= "main" (:out (git "branch" "--show-current")))
               (:ok? (git "fetch" "-q" "origin"))
               (:ok? (git "merge" "-q" "--ff-only" "origin/main")))
        (normalln "The root is on the commit delivered")
        (errorln
         "The root is not on the commit delivered: it is not on `main`, or has work of its own")))))
