(ns tasks.chantier-close
  "Closes a chantier: `bb chantier close <name>`. Its directory is deleted, and its branch on GitHub, only when nothing would be
  lost: everything is looked at first, and nothing forces it."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [auto-build.tasks.ship       :as ship]
   [babashka.fs                 :as fs]
   [clojure.edn                 :as edn]
   [clojure.string              :as str]
   [tasks.chantier-list         :as chantier-list]
   [tasks.clones                :as clones]
   [tasks.propagate             :as propagate]
   [tasks.secrets               :as secrets]))

(def rebuilt
  "The files git ignores that the tools write again by themselves. Any other, as a file of settings, is nowhere else.
  `.dev-db` is the development database of agora: it is made again, without its trial accounts."
  #{".DS_Store" ".clj-kondo" ".cpcache" ".dev-db" ".dir-locals-2.el" ".eslintcache" ".idea" ".lsp"
    ".npm" ".nrepl-port" ".shadow-cljs" "audit-report.json" "codox" "node_modules" "target"
    "target-tools"})

(def own-files
  "What the directory of a chantier has beside its clones, that it does without."
  (into rebuilt [build-chantier/filename "bb.edn" "clojure" "CLAUDE.md" ".claude"]))

(defn- rebuilt?
  [path]
  (some #(or (rebuilt %) (str/ends-with? % ".log") (str/ends-with? % ".iml"))
        (str/split path #"/")))

(defn leftovers
  "What the clone in `dir` has that its branch `target` on GitHub does not, a line each, or why it can't be known. `branch`, the one
  of the chantier, may have commits on GitHub that are not here. A link to the settings kept in `root` is not one."
  [root dir target branch]
  (if-not (:ok? (ship/sh dir "git" "fetch" "-q" "--prune" "origin"))
    ["GitHub does not answer"]
    (try (let [refs (chantier-list/lines dir
                                         "for-each-ref" "--format=%(refname)"
                                         "refs/heads" (str "refs/remotes/origin/" branch))]
           (concat (for [c (apply chantier-list/lines
                                  dir
                                  (concat ["log" "--format=%h %s" "HEAD"]
                                          refs
                                          ["--not" (str "refs/remotes/origin/" target)]))]
                     (str "not on " target ": " c))
                   (for [line (chantier-list/lines dir
                                                   "-c" "core.quotePath=false"
                                                   "status" "--porcelain"
                                                   "--branch" "--ignored")
                         :let [path (subs line 3)]
                         :when (not (or (str/starts-with? line "##") ;; the branch, first: a first line may lose its blanks
                                        (and (str/starts-with? line "!!")
                                             (or (rebuilt? path)
                                                 (secrets/linked? root (fs/path dir path))))))]
                     (str (cond
                            (str/starts-with? line "!!") "ignored by git: "
                            (str/starts-with? line "??") "not tracked: "
                            :else "not committed: ")
                          path))
                   (for [s (chantier-list/lines dir "stash" "list")] (str "stashed: " s))))
         (catch clojure.lang.ExceptionInfo e [(ex-message e)]))))

(defn- delete-branch!
  "Deletes `branch` on GitHub, as it was last read in the clone `dir`. Is it no longer there?"
  [dir branch]
  (let [{:keys [ok? out]}
        (ship/sh dir "git" "rev-parse" "-q" "--verify" (str "refs/remotes/origin/" branch))]
    (or (not ok?)
        (:ok? (ship/sh dir
                       "git" "push"
                       "-q" (str "--force-with-lease=refs/heads/" branch ":" (str/trim out))
                       "origin" (str ":refs/heads/" branch))))))

(defn run
  "Closes the `chantier` of the monorepo in `root`, see the namespace. Returns an exit code: when it is not 0, its directory is there."
  [{:keys [title subtitle normalln errorln]} root chantier]
  (title "Chantier: close" chantier)
  (if-let [dir (clones/chantier-dir root (str chantier))]
    (let [config (propagate/read-config root)
          {:keys [projects socle branch]} ;; as it is: a clone missing would have it refused whole
          (edn/read-string (slurp (str (fs/path dir build-chantier/filename))))
          branch (or branch chantier)
          declared (map (comp str fs/file-name) (remove nil? (cons socle (vals projects))))
          git? #(fs/exists? (fs/path dir % ".git"))
          there (map (comp str fs/file-name) (fs/list-dir dir))
          repos (sort (distinct (concat declared (filter git? there))))
          target (partial propagate/target-branch config)
          left (into
                (sorted-map)
                (comp (map deref) (filter (comp seq second)))
                (mapv
                 (fn [repo]
                   (future
                    [repo
                     (cond
                       (not (git? repo)) ["not cloned, remove it from chantier.edn"]
                       (= branch (target repo)) [(str "on " branch ", that is not to be deleted")]
                       :else (doall
                              (leftovers root (str (fs/path dir repo)) (target repo) branch)))]))
                 repos))
          others (sort (remove (into own-files repos) there))]
      (if (or (seq left) (seq others))
        (do (doseq [[repo lines] left]
              (subtitle repo)
              (run! errorln lines))
            (when (seq others) (errorln "Beside the clones:" (str/join ", " others)))
            (errorln "Nothing is deleted: deliver, commit or delete this first")
            1)
        (if-let [kept (seq (remove #(delete-branch! (str (fs/path dir %)) branch) repos))]
          (do (errorln "GitHub kept the branch"
                       branch
                       "of"
                       (str/join ", " kept)
                       "- the chantier is still there, run it again")
              1)
          (do (fs/delete-tree dir {:force true})
              (normalln "Closed, it had:" (str/join ", " repos))
              0))))
    (do (errorln "No chantier"
                 (str "`" chantier "`,")
                 (if-let [open (seq (clones/chantiers root))]
                   (str "those open are: " (str/join ", " open))
                   "none is open"))
        1)))
