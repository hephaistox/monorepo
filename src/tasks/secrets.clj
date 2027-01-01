(ns tasks.secrets
  "The settings of this computer, as `.env`, that git must never have: kept once in `secrets/<project>/`, at the root of the monorepo,
  at the path they have in the project, and linked in the clones of the chantiers. Only their names are read, never their content."
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]))

(def directory "Where they are kept, at the root of the monorepo, ignored by git." "secrets")

(defn- files
  "The paths of what is kept for the project `repo`, in its directory."
  [root repo]
  (let [dir (fs/path root directory repo)]
    (when (fs/directory? dir)
      (->> (fs/glob dir "**" {:hidden true})
           (remove #(or (fs/directory? %) (= ".DS_Store" (str (fs/file-name %)))))
           (map #(str (fs/relativize dir %)))
           sort))))

(defn link!
  "Links in `clone` what is kept for the project `repo`. A file its git does not ignore could be committed: it is only named."
  [{:keys [normalln errorln]} root repo clone]
  (doseq [path (files root repo)
          :let [link (fs/path clone path)
                kept (fs/path root directory repo path)]]
    (if (:ok? (ship/sh (str clone) "git" "check-ignore" "-q" "--" path))
      (do (fs/create-dirs (fs/parent link))
          ;; relative, as the directory of the monorepo may move
          (fs/create-sym-link link (fs/relativize (fs/parent link) kept))
          (normalln repo "-" path "linked to" (str directory "/" repo "/" path)))
      (errorln repo "-" path "is not linked: git does not ignore it in the project"))))

(defn linked?
  "Is `path` only links to what is kept in `root`, itself or all that its directory has? Nothing is lost with it."
  [root path]
  (cond
    (fs/sym-link? path) (let [dir (fs/canonicalize (fs/parent path))]
                          (fs/starts-with? (fs/normalize (fs/path dir (fs/read-link path)))
                                           (fs/path (fs/canonicalize root) directory)))
    (fs/directory? path) (let [inside (fs/list-dir path)]
                           (and (seq inside) (every? (partial linked? root) inside)))
    :else false))
