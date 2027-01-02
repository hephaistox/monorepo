(ns tasks.propagate
  "Propagates a change of a project to the projects depending on it, layer after layer of the topological order of
  the dependency graph (`deps.edn` files, sub projects included, and the `auto-build` pin of `bb.edn`).

  The projects are read on GitHub, in clones made for the time of the command: a commit kept on the computer is delivered
  from its chantier first. Nothing is done in a project but by its own command, `bb la --pins-only`: from its published branch, in a temporary
  copy, it pins its hephaistox dependencies, copies its shared files, makes one commit, pushes it on a branch and moves
  `main`, or `la` for an application, to it once checked by GitHub. Here are only the choice of the projects, their order,
  what stops, and the report. A project is started as soon as those it depends on have pushed their commit, that it is
  given, and every one is checked at the same time; its branch moves after theirs. One that fails stays on its branch, and
  so do those depending on it: a project not delivered keeps its former pins, so it still works.

  By default, one wave: every project whose dependencies are up to date, all at once; run again, once they are tried, it
  does the next one. With `--sequence`, the waves follow each other to the last project. A static site waits for the
  projects it copies files from too; once checked, `main` does not move: its own `bb prod` puts it online. The static sites,
  then the applications, are tried one by one once all is delivered, see `tasks.trials`. A private repository is told by (P).

  The monorepo is one of the projects: once its `main` moved, the root, where the command runs, follows, unless work is under
  way there.

  With `--check`, every project is tested here first, one after the other, and pushed only when its tests
  pass. With `--except <project>`, that project is left alone, as one not allowed. With `--only <project>`, only that
  project follows, once those it depends on did. The chains of the commits pushed are awaited at the end."
  (:require
   [auto-build.project.cfg-mgt   :refer [extract-project]]
   [auto-build.project.deps      :as pd]
   [auto-build.tasks.maintenance :as maintenance]
   [auto-build.tasks.ship        :as ship]
   [babashka.fs                  :as fs]
   [clojure.edn                  :as edn]
   [clojure.set                  :as set]
   [clojure.string               :as str]
   [tasks.clones                 :as clones]
   [tasks.common                 :refer [monorepo-deps]]
   [tasks.la                     :as la]
   [tasks.trials                 :as trials]))

;; ********************************************************************************
;; Shell
;; ********************************************************************************

(defn- ok? [res] (:ok? res))

(defn- git [dir & args] (apply ship/sh dir "git" args))

(defn- git!
  [dir & args]
  (let [res (apply git dir args)]
    (when-not (ok? res)
      (throw (ex-info (format "`git %s` failed in %s: %s" (str/join " " args) dir (:err res)) res)))
    (:out res)))

(defn- has-ref? [dir ref] (ok? (git dir "rev-parse" "--verify" "-q" (str ref "^{commit}"))))

(defn- sha-of [dir ref] (git! dir "rev-parse" (str ref "^{commit}")))

;; ********************************************************************************
;; Dependency graph
;; ********************************************************************************

(def config-file
  "The projects, at the root of the monorepo: those `bb propagate` may push to, `:projects`, and the branch
  each one receives its commits on, `:target-branches`, `main` for a project not listed. `:sites` are the projects
  delivered from their directory only."
  "projects.edn")

(defn read-config
  "The projects of the monorepo at `root`, see [[config-file]]."
  [root]
  (let [f (fs/path root config-file)] (if (fs/exists? f) (edn/read-string (slurp (str f))) {})))

(defn target-branch
  "The branch `repo` receives its commits on."
  [config repo]
  (get-in config [:target-branches repo] "main"))

(defn alias-repo
  "The repo among `repos` named after the hephaistox dependency `dep-alias`: `auto-web-clj` is in `auto_web`."
  [repos dep-alias]
  (let [segments (str/split (extract-project dep-alias) #"-")]
    (->> (range (count segments) 0 -1)
         (map #(str/join "_" (take % segments)))
         (filter (set repos))
         first)))

(defn- dep-repo
  "The repo of `tree` (repo -> canonical directory) holding the dependency `dep-alias`: the one its directory `dir`
  is in, otherwise the one named after it."
  [tree dep-alias dir]
  (or (when dir
        (let [d (str (fs/canonicalize dir))]
          (some (fn [[repo w]] (when (or (= d w) (str/starts-with? d (str w "/"))) repo)) tree)))
      (alias-repo (keys tree) dep-alias)))

(defn bb-dirs
  "The directories of the project in `w` whose `bb.edn` may pin a dependency: its own, and those just below it, where a
  project keeps its tools apart from what it runs."
  [w]
  (->> (cons (fs/path w "bb.edn") (sort (fs/glob w "*/bb.edn")))
       (filter fs/exists?)
       (map (comp str fs/parent))))

(defn- canonical-tree [projects] (update-vals projects #(str (fs/canonicalize (:dir %)))))

(defn upstreams
  "The repos of `projects` the project `repo` depends on."
  [printers projects repo]
  (let [tree (canonical-tree projects)
        w (get-in projects [repo :dir])]
    (-> (set (concat (for [d (maintenance/project-dirs printers w)
                           {:keys [dep-alias dir]} (monorepo-deps d printers)]
                       (dep-repo tree dep-alias dir))
                     (for [d (bb-dirs w)
                           {:keys [dep-alias]} (pd/bb-hephaistox-deps printers d)]
                       (dep-repo tree dep-alias nil))))
        (disj nil repo))))

(defn downstream
  "`source` and the repos of `graph` (repo -> the repos it depends on) depending on it, transitively."
  [graph source]
  (loop [found #{source}]
    (let [all (into found (for [[r ups] graph :when (some found ups)] r))]
      (if (= all found) found (recur all)))))

(defn layers
  "`repos` in layers: each repo comes after the repos of `graph` it depends on; sorted in a layer."
  [graph repos]
  (loop [result []
         left (set repos)]
    (if (empty? left)
      result
      (let [ready (sort (filter #(empty? (set/intersection (get graph % #{}) (disj left %))) left))]
        (when (empty? ready) (throw (ex-info "Dependency cycle" {:repos left})))
        (recur (conj result (vec ready)) (set/difference left (set ready)))))))

;; ********************************************************************************
;; What the projects are
;; ********************************************************************************

(defn write-deps-files!
  "Writes in `w` the files telling the dependencies of the project in `repo-dir`, as they are at `ref`."
  [repo-dir w ref]
  (fs/create-dirs w)
  (doseq [f (str/split-lines (git! repo-dir "ls-tree" "-r" "--name-only" ref))
          :when (re-find #"(^|/)(deps|bb|ext_src)\.edn$" f)]
    (fs/create-dirs (fs/parent (fs/path w f)))
    (spit (str (fs/path w f)) (git! repo-dir "show" (str ref ":" f)))))

(defn- read-project
  "Reads in `w` what the project in `repo-dir` depends on, as published on `target`, `:head` being that commit. It is `:waiting?` when its `main` has not the commit
  published: a `site?` or an application waits for its `bb prod`."
  [repo-dir w target site?]
  (let [remote-ref (str "refs/remotes/origin/" target)
        main "refs/remotes/origin/main"]
    (write-deps-files! repo-dir w remote-ref)
    {:dir w
     :repo-dir repo-dir
     :target target
     :site? site?
     :waiting? (boolean (and (not= "main" target)
                             (has-ref? repo-dir main)
                             (not= (sha-of repo-dir main) (sha-of repo-dir remote-ref))))
     :head (sha-of repo-dir remote-ref)}))

(defn github-repo
  "The `owner/name` of the github repo of `repo-dir`, `nil` when its origin is not on github."
  [repo-dir]
  (some->> (:out (git repo-dir "remote" "get-url" "origin"))
           (re-find #"github\.com[:/](.+?)(?:\.git)?$")
           second))

(defn private?
  "Is the repository of `repo-dir` private on GitHub? `nil` when it is not there, or does not answer."
  [repo-dir]
  (when-let [gh (github-repo repo-dir)]
    (let [{:keys [out]
           :as res}
          (ship/sh repo-dir "gh" "repo" "view" gh "--json" "isPrivate" "-q" ".isPrivate")]
      (when (ok? res) (= "true" out)))))

(defn shown
  "The name of the project `repo` as it is told: (P) after a private one."
  [projects repo]
  (str repo (when (get-in projects [repo :private?]) " (P)")))

(defn make-tree
  "Clones each project of `repos` from GitHub and reads it (see [[read-project]]), all at the same time, in a temporary directory,
  `repos` holding the clones and `deps` the files telling their dependencies, laid out as a chantier. A project whose target
  branch can't be read is left out. Returns `{:dir, :projects}`."
  [{:keys [errorln]} root config repos]
  (let [dir (str (fs/canonicalize (fs/create-temp-dir {:prefix "propagate"})))]
    {:dir dir
     :projects
     (->> repos
          ;; Each repo in its own thread: most of the time is spent waiting for its remote
          (mapv (fn [repo]
                  (future
                   (let [target (target-branch config repo)]
                     (if-let [repo-dir (clones/clone! root repo target (fs/path dir "repos" repo))]
                       [repo
                        (assoc (read-project repo-dir
                                             (str (fs/path dir "deps" repo))
                                             target
                                             (boolean (some #{repo} (:sites config))))
                               :private? (private? repo-dir)
                               :local-address (get-in config [:local-addresses repo]))]
                       (errorln (format "`%s`: no `%s` on GitHub, left out" repo target)))))))
          (keep deref)
          (into {}))}))

(defn pins-of
  "The hephaistox dependencies the project `repo` pins on another one of `projects`: `{:dep-alias :repo :sha}` each."
  [printers projects repo]
  (let [tree (canonical-tree projects)
        w (get-in projects [repo :dir])]
    (->> (distinct (cons w (bb-dirs w)))
         (mapcat #(maintenance/hephaistox-pins printers %))
         (keep (fn [{:keys [dep-alias dep dir]}]
                 (when-let [r (dep-repo tree
                                        dep-alias
                                        (some->> (:hephaistox/dir dep)
                                                 (fs/path dir)))]
                   {:dep-alias dep-alias
                    :repo r
                    :sha (:git/sha dep)})))
         distinct)))

;; ********************************************************************************
;; A project
;; ********************************************************************************

(defn- shared-files
  "What the project `repo` copies from the others of `projects`, its `ext_src.edn`: `{:dep-alias :repo :files}` each, a file
  being `[from to]`."
  [projects repo]
  (let [f (fs/path (get-in projects [repo :dir]) "ext_src.edn")]
    (when (fs/exists? f)
      (for [[dep-alias {:keys [files]}] (edn/read-string (slurp (str f)))
            :let [r (dep-repo (canonical-tree projects) dep-alias nil)]
            :when r]
        {:dep-alias dep-alias
         :repo r
         :files (map #(if (string? %) [% %] %) files)}))))

(defn la-args
  "The arguments of `bb la` for the project `repo`: `shas` are the commits just pushed of those it depends on, `{repo sha}`,
  and `told` the file where it writes its own."
  [printers projects repo shas told {:keys [check? dry-run?]}]
  (concat ["--pins-only"]
          (mapcat (fn [[dep-alias sha]] ["--pin" (str dep-alias "=" sha)])
           (sort (into {}
                       (keep (fn [{:keys [dep-alias]
                                   r :repo}]
                               (when-let [sha (get shas r)] [dep-alias sha])))
                       (concat (pins-of printers projects repo) (shared-files projects repo)))))
          (when check? ["--check"])
          (when dry-run? ["--dry-run"])
          ["--pushed" (str told)]))

(defn failure-reason
  "Why `bb la` failed, along the text of its `log`: what it says last."
  [log]
  (if (str/includes? log "Unknown option: \"--pins-only\"")
    "its auto-build does not know `bb la --pins-only`: deliver it once by `bb la --keep --pins`, in its directory"
    (or (la/last-said log) "it says nothing")))

(defn deliver-projects!
  "Delivers the projects of `order`, see `tasks.la/deliver-all!`, each by its own `bb la --pins-only`, its output being
  printed at once when it ends. One depending on a project of `awaited`, late and not chosen, is left alone. Returns
  `{repo {:status :pushed|:tried|:up-to-date|:dry-run|:failed|:skipped, :sha, :reason}}`."
  [{:keys [normalln errorln subtitle uri-str]
    :as printers}
   root
   projects
   graph
   order
   awaited
   {:keys [check? dry-run?]
    :as opts}]
  (let [in-target #(fs/path (fs/canonicalize root) "target" "propagate" (str %1 %2))
        waits-for (fn [repo] (first (sort (set/intersection (set (get graph repo)) awaited))))
        ;; their tests would share the computer
        computer (java.util.concurrent.Semaphore. 1)
        say! (fn [f] (locking computer (f)))
        _ (doseq [left (la/stop-left! (fs/parent (in-target "" "log")))]
            (normalln "Stopped, left by a command killed:" (uri-str left)))
        ends (la/deliver-all!
              graph
              order
              {:on-interrupt (partial la/tell-interrupted! printers)}
              (fn [repo shas pushed! stopped?]
                (if (waits-for repo)
                  :skipped
                  (let [told (in-target repo ".pushed")
                        log (in-target repo ".log")
                        _ (fs/delete-if-exists told)
                        _ (when check? (.acquire computer))
                        free! (let [held (atom check?)]
                                #(when (first (reset-vals! held false)) (.release computer)))
                        _ (say! #(normalln (shown projects repo)
                                           "- being delivered, followed in"
                                           (uri-str (str log))))
                        result (try (la/deliver!
                                     {:dir (get-in projects [repo :repo-dir])
                                      :env {}
                                      :args (la-args printers projects repo shas told opts)
                                      :log (str log)
                                      :told told
                                      :site? (and (get-in projects [repo :site?]) (not dry-run?))
                                      :address (get-in projects [repo :local-address])}
                                     (fn [sha] (free!) (pushed! sha))
                                     stopped?)
                                    (finally (free!)))]
                    (say! #(do (subtitle (format "%s, on %s"
                                                 (shown projects repo)
                                                 (get-in projects [repo :target])))
                               (print (slurp (str log)))
                               (flush)))
                    result))))
        lost? #(#{:failed :skipped} (ends %))]
    (into {}
          (for [repo order
                :let [told (in-target repo ".pushed")
                      sha (when (fs/exists? told) (not-empty (slurp (str told))))
                      result (case (ends repo)
                               :failed {:status :failed
                                        :reason (failure-reason (slurp (str (in-target repo
                                                                                       ".log"))))}
                               :skipped {:status :skipped
                                         :reason
                                         (if-let [r (waits-for repo)]
                                           (format "`%s` has to be updated first" r)
                                           (format "`%s` is not delivered, it is left as it was"
                                                   (first (filter lost? (sort (get graph repo))))))}
                               {:status (cond
                                          (nil? sha) :up-to-date
                                          dry-run? :dry-run
                                          :else :pushed)
                                :sha sha})]]
            (do (when (:reason result)
                  (errorln (shown projects repo) "-" (name (:status result)) "-" (:reason result)))
                [repo result])))))

(defn late-repos
  "The repos of `graph` to update: those whose pins move (`moves?`), and those depending on them."
  [graph moves? repos]
  (into #{} (mapcat #(downstream graph %)) (filter moves? repos)))

(defn next-repos
  "The repos among `late` depending on no other one of them in `graph`, sorted: they can be updated now."
  [graph late]
  (sort (filter #(empty? (set/intersection (set (get graph %)) (disj late %))) late)))

(defn- graph-of
  "The projects each one of `projects` waits for, `{repo repos}`: those it depends on and, for a static site, that nothing
  waits for, those it copies files from too."
  [printers projects]
  (into {}
        (for [[r {:keys [site?]}] projects]
          [r
           (cond-> (upstreams printers projects r)
             site? (into (map :repo) (shared-files projects r)))])))

(defn dependents
  "The projects among `repos` depending on one of `sources`, directly or not, as published on GitHub: by their pins, by the files
  they copy, or by the rules of the `socle`, that all follow. `{:repos :unread}`, those GitHub did not give being in `:unread`."
  [printers root config repos socle sources]
  (if (some #{socle} sources)
    {:repos (set (remove (set sources) repos))
     :unread []}
    (let [{:keys [dir projects]} (make-tree printers root config repos)]
      (try (let [graph (into {}
                             (for [r (keys projects)]
                               [r
                                (into (upstreams printers projects r)
                                      (map :repo)
                                      (shared-files projects r))]))]
             {:repos (set (remove (set sources) (mapcat (partial downstream graph) sources)))
              :unread (sort (remove projects repos))})
           (finally (fs/delete-tree dir))))))

(defn- late-files?
  "Does the static site `repo` hold a former version of a file it copies? An env file also holds its own lines: it is left
  out."
  [projects repo]
  (let [blob (fn [r file]
               (let [{:keys [repo-dir head]} (get projects r)
                     res (git repo-dir "rev-parse" "--verify" "-q" (str head ":" file))]
                 (when (ok? res) (:out res))))]
    (some (fn [{:keys [files]
                r :repo}]
            (some (fn [[from to]]
                    (and (not (str/ends-with? to ".env")) (not= (blob r from) (blob repo to))))
                  files))
          (shared-files projects repo))))

(defn- late?
  "Has `repo` a pin, or for a static site a file it copies, behind the heads of `projects`?"
  [printers projects repo]
  (boolean (or (and (get-in projects [repo :site?]) (late-files? projects repo))
               (some (fn [{:keys [sha]
                           r :repo}]
                       (not= sha (get-in projects [r :head])))
                     (pins-of printers projects repo)))))

;; ********************************************************************************
;; Watch
;; ********************************************************************************

(def not-awaited
  "The workflows, by their name, nothing waits for: they follow a commit and hold nothing back."
  #{"Documentation"})

(def watch-minutes "How long [[watch-runs]] waits for the CI, at most." 15)

(defn watch-runs
  "Waits until the workflow runs of the `pushed` commits (`{:repo :dir :sha :gh}`) are completed, but the
  [[not-awaited]] ones, at most [[watch-minutes]]. Returns `true` when none failed."
  [{:keys [normalln errorln]} pushed]
  (let [watched (filter :gh pushed)
        ;; GitHub not answering is no result: it is asked again at the next turn
        runs-of (fn [{:keys [repo dir sha]}]
                  (try (->> (ship/runs-of dir sha nil)
                            (remove (comp not-awaited :workflowName))
                            (mapv #(assoc % :repo repo)))
                       (catch clojure.lang.ExceptionInfo _ [])))
        success? #(contains? ship/ok-conclusions (:conclusion %))
        turns (quot (* watch-minutes 60 1000) (max 1 ship/pause-ms))]
    (normalln "Waiting for the CI of" (count watched) "commit(s)")
    (loop [n 1]
      (Thread/sleep ship/pause-ms)
      (let [runs-by-commit (mapv runs-of watched)
            runs (apply concat runs-by-commit)
            done? (and (every? seq runs-by-commit) (every? #(= "completed" (:status %)) runs))]
        (if (or done? (<= turns n))
          (do (doseq [{:keys [repo workflowName conclusion status url]
                       :as run}
                      (sort-by :repo runs)]
                ((if (success? run) normalln errorln)
                 (format "%-10s %-22s %s %s"
                         repo
                         workflowName
                         (if (= status "completed") conclusion status)
                         url)))
              (and done? (every? success? runs)))
          (recur (inc n)))))))

;; ********************************************************************************
;; Task
;; ********************************************************************************

(defn parse-args
  "The options of the command line `args`."
  [args]
  (loop [[a & more] args
         res {}]
    (cond
      (nil? a) res
      (#{"--check" "-c"} a) (recur more (assoc res :check? true))
      (#{"--except" "-e"} a) (recur (rest more) (update res :except (fnil conj #{}) (first more)))
      (#{"--only" "-o"} a) (recur (rest more) (update res :only (fnil conj #{}) (first more)))
      (= "--dry-run" a) (recur more (assoc res :dry-run? true))
      (#{"--sequence" "-s"} a) (recur more (assoc res :sequence? true))
      :else (recur more (update res :projects (fnil conj []) a)))))

(defn- follow-root!
  "Moves `root` to the commit of the monorepo just delivered, see [[tasks.clones/update-root!]]; changes not committed there leave it as it is."
  [{:keys [errorln]
    :as printers}
   root]
  (if (str/blank? (:out (git root "status" "--porcelain")))
    (clones/update-root! printers root)
    (errorln "The root is not on the commit delivered: it has changes not committed")))

(defn- trials-of
  "What there is to try of `repos`, see [[tasks.trials/to-try]]."
  [root projects results repos]
  (let [log #(str (fs/path (fs/canonicalize root) "target" "propagate" (str %1 %2)))]
    (into []
          (keep (fn [r]
                  (let [{:keys [repo-dir target site? local-address]} (get projects r)]
                    (trials/to-try repo-dir
                                   {:name (shown projects r)
                                    :target target
                                    :site? site?
                                    :address local-address
                                    :log (log r "-trial.log")
                                    :reason (when (and site?
                                                       (= :pushed (get-in results [r :status])))
                                              (la/not-started (slurp (log r ".log"))))}))))
          repos)))

(defn propagate
  "Propagates the change of `source` in the monorepo at `root` (see the namespace). Returns an exit code."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root
   source
   {:keys [except only sequence?]
    :as opts}]
  (let [config (read-config root)
        repos (sort (:projects config))
        unknown (first (remove (set repos) (concat [source] except only)))
        sites (set (:sites config))
        repos (remove (set except) repos)]
    (cond
      (or unknown (contains? except source) (some (set except) only))
      (do (errorln "Unknown project" (uri-str (or unknown source))
                   "- choose one among:" (str/join ", " repos))
          1)
      (sites source)
      (do (errorln
           (uri-str source)
           "is a static site, no project depends on it: deliver it from its directory, by `bb la`")
          1)
      :else
      (let [{:keys [projects]
             :as tree}
            (make-tree printers root config repos)
            _ (when-not (projects source)
                (fs/delete-tree (:dir tree))
                (throw (ex-info (str "`" source "` can't be read on GitHub") {::unread true})))
            absent (remove projects repos)
            graph (graph-of printers projects)
            names (fn [repos] (str/join ", " (map #(shown projects %) repos)))
            followers (downstream graph source)
            plan (layers graph followers)
            lates (->> (disj followers source)
                       (mapv (fn [r] (future (when (late? printers projects r) r))))
                       (into #{} (keep deref)))
            late (late-repos graph lates followers)
            chosen (cond
                     only (conj only source)
                     sequence? (set (apply concat plan))
                     :else (conj (set (next-repos graph late)) source))
            order (filter chosen (apply concat plan))
            _ (title "Propagation of" source)
            ;; told, not failing: the others can go
            _ (when (seq absent)
                (errorln "Not read on GitHub, they keep their pins:" (str/join ", " absent)))
            _ (normalln "Layers:" (str/join " → " (map names plan)))
            _ (normalln "Now:" (names order))
            results
            (deliver-projects! printers root projects graph order (set/difference late chosen) opts)
            pushed (for [[repo {:keys [status sha]}] results
                         :when (= :pushed status)
                         :let [repo-dir (get-in projects [repo :repo-dir])
                               gh (github-repo repo-dir)]]
                     {:repo repo
                      :dir repo-dir
                      :sha sha
                      :gh gh})
            failed? (some #(#{:failed :skipped} (:status %)) (vals results))
            left
            (into #{} (remove #(#{:pushed :up-to-date :dry-run} (get-in results [% :status]))) late)
            to-put-online (sort (filter #(and (not (left %))
                                              (or (= :pushed (get-in results [% :status]))
                                                  (get-in projects [% :waiting?])))
                                        followers))]
        (title "Propagation of" source "is done")
        (doseq [{:keys [repo sha gh]} pushed]
          (normalln (format "%-10s %s"
                            (shown projects repo)
                            (if gh (str "https://github.com/" gh "/commit/" sha) sha))))
        (doseq [[repo {:keys [status reason]}] results
                :when (#{:failed :skipped} status)]
          (errorln (format "%-10s %s: %s" (shown projects repo) (name status) reason)))
        (when (= :pushed (get-in results [clones/monorepo :status])) (follow-root! printers root))
        (when-not (:dry-run? opts)
          (trials/try-all! printers (trials-of root projects results to-put-online)))
        (when (seq left)
          (normalln (str "Next, once these are tried, by the same command: "
                         (names (next-repos graph left)))))
        (when-let [sites (seq (filter #(get-in projects [% :site?]) to-put-online))]
          (normalln
           (str
            "Static sites not online yet, once tried and agreed `bb prod` in the directory of each: "
            (names sites))))
        (when (empty? left) (normalln "Every project is up to date"))
        ;; the checks are read from the clones: they are deleted after. The copy a project keeps after a failure is a worktree of
        ;; its clone
        (if failed?
          (do (normalln "The clones are kept in" (uri-str (:dir tree))) 1)
          (try (if (or (not-any? :gh pushed) (watch-runs printers pushed)) 0 1)
               (finally (fs/delete-tree (:dir tree)))))))))

(defn run
  "`bb propagate <project> [--sequence] [--except <project>] [--only <project>] [--check] [--dry-run]`."
  [{:keys [errorln]
    :as printers}
   cli-args]
  (let [{:keys [projects]
         :as opts}
        (parse-args cli-args)]
    (if (= 1 (count projects))
      (try (propagate printers "." (first projects) opts)
           (catch clojure.lang.ExceptionInfo e
             (when-not (::unread (ex-data e)) (throw e))
             (errorln (ex-message e))
             1))
      (do
        (errorln
         "Usage: bb propagate <project> [--sequence] [--except <project>] [--only <project>] [--check] [--dry-run]")
        2))))
