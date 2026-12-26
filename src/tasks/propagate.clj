(ns tasks.propagate
  "Propagates a change of a project to the projects depending on it, layer after layer of the topological order of
  the dependency graph (`deps.edn` files, sub projects included, and the `auto-build` pin of `bb.edn`).

  Each project is checked out in a worktree of its target branch on its remote, in a temporary directory laid out as
  the monorepo: the local checkouts and their branches are never touched. A project gets its hephaistox
  dependencies pinned on the commit just pushed by the projects it depends on, its shared files copied from them
  (`ext_src.edn`), one commit, then a push on a branch of its own, with a pull request for an application. It is prepared
  as soon as those it depends on are, with the others, and every project is checked at the same time. Then each target branch, `main`, or `la` for an
  application, moves to that very commit once its checks succeeded and its dependencies moved. Never changed, a commit
  is pinned before its delivery ends. One that fails stays on its branch, and so do those depending on it.

  By default, one wave: every project whose dependencies are up to date, all at once; run again, once they are tried, it
  does the next one. With `--sequence`, the waves follow each other to the last project. A static site is in none: it
  is delivered from its directory, by `bb claude-ship`, that starts it on the computer before it goes online.

  With `--branch <name>`, a project having that branch, the change itself or the adaptation a consumer needs, gets
  it rebased on its target branch before its pins; its chain tests it on its branch, as the others. With `--check`, every
  project is tested locally first (`bb gha`, after `npm ci` for a project with npm packages) and pushed only when its
  tests pass; so is an adaptation in a project out of github, that no chain tests. A project not pushed keeps
  its former pins, so it still works; the projects depending on it are skipped. With `--except <project>`, that project
  is left alone, as one not allowed. With `--only <project>`, only that project follows, once those it depends on did. The chains of the
  commits pushed are awaited at the end."
  (:require
   [auto-build.project.cfg-mgt   :refer [extract-project local-repos]]
   [auto-build.project.deps      :as pd]
   [auto-build.tasks.maintenance :as maintenance]
   [auto-build.tasks.ship        :as ship]
   [babashka.fs                  :as fs]
   [babashka.process             :as p]
   [clojure.edn                  :as edn]
   [clojure.set                  :as set]
   [clojure.string               :as str]
   [tasks.common                 :refer [monorepo-deps]]
   [tasks.latest                 :as latest]
   [tasks.shared                 :as shared]))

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

(defn- head [dir] (git! dir "rev-parse" "HEAD"))

;; ********************************************************************************
;; Dependency graph
;; ********************************************************************************

(def config-file
  "The projects `bb propagate` may push to, `:projects`, all the repos of the monorepo when absent, and the branch
  each one receives its commits on, `:target-branches`, `main` for a project not listed. `:sites` are the projects
  delivered from their directory only."
  "resources/propagate.edn")

(defn read-config
  "The configuration of `bb propagate` in the monorepo at `root`, see [[config-file]]."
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
;; Worktrees
;; ********************************************************************************

(defn- checkout-project
  "Adds the worktree `w` of `repo-dir` at the head of `target` on its remote. With the branch `branch`, `w` gets that
  branch rebased on it. The `source?` project gets its local `target` when it is ahead."
  [repo-dir w target source? branch]
  (let [remote-ref (str "refs/remotes/origin/" target)
        local-ref (str "refs/heads/" target)]
    (git! repo-dir "worktree" "add" "-q" "--detach" w remote-ref)
    (let [base (head w)
          project {:dir w
                   :repo-dir repo-dir
                   :target target
                   :base base}
          branch-ref (when branch
                       (first (filter #(has-ref? repo-dir %)
                                      [(str "refs/heads/" branch)
                                       (str "refs/remotes/origin/" branch)])))
          ancestor? #(ok? (git repo-dir "merge-base" "--is-ancestor" %1 %2))]
      (cond
        branch-ref (do (git! w "checkout" "-q" "--detach" branch-ref)
                       (if (ok? (git w "rebase" "-q" remote-ref))
                         (assoc project :branch? true)
                         (do (git w "rebase" "--abort")
                             (assoc project
                                    :branch? true
                                    :error (format "the branch `%s` doesn't rebase on `origin/%s`"
                                                   branch
                                                   target)))))
        (and source? (has-ref? repo-dir local-ref) (not (ancestor? local-ref remote-ref)))
        (if (ancestor? remote-ref local-ref)
          (do (git! w "checkout" "-q" "--detach" local-ref) project)
          (assoc project
                 :error
                 (format "the local `%s` has diverged from `origin/%s`" target target)))
        :else project))))

(defn make-tree
  "Checks out each project of `repos` in a worktree of a temporary directory laid out as the monorepo (see
  [[checkout-project]]), all at the same time. A project whose target branch can't be fetched is left out. Returns `{:dir, :projects}`."
  [{:keys [errorln]} root config repos source branch]
  (let [dir (str (fs/create-temp-dir {:prefix "propagate"}))]
    (when (fs/exists? (fs/path root ".zprintrc"))
      (fs/copy (fs/path root ".zprintrc") (fs/path dir ".zprintrc")))
    {:dir dir
     :projects
     (->>
       repos
       ;; Each repo in its own thread: most of the time is spent waiting for its remote
       (mapv
        (fn [repo]
          (future
           (let [repo-dir (str (fs/canonicalize (fs/path root repo)))
                 target (target-branch config repo)]
             (if (and (ok? (git repo-dir "fetch" "-q" "origin"))
                      (has-ref? repo-dir (str "refs/remotes/origin/" target)))
               [repo
                (checkout-project repo-dir (str (fs/path dir repo)) target (= repo source) branch)]
               (errorln (format "`%s`: no `origin/%s`, left out" repo target)))))))
       (keep deref)
       (into {}))}))

(defn remove-tree
  "Removes the worktrees of `tree` and its directory."
  [{:keys [dir projects]}]
  (doseq [{:keys [repo-dir]
           w :dir}
          (vals projects)]
    (git repo-dir "worktree" "remove" "--force" w))
  (fs/delete-tree dir))

;; ********************************************************************************
;; A project
;; ********************************************************************************

(defn- write-pin
  "An `update-fn` for [[tasks.latest/pin]] on the `file` of the dependency `dep`: when only its sha changes, only the sha
  is written, so the comments and the layout stay; else `update-fn` writes the file anew."
  [update-fn dep file]
  (fn [dir path pinned]
    (let [f (str (fs/path dir file))
          former (:git/sha dep)]
      (if (and former (= (dissoc dep :git/sha) (dissoc pinned :git/sha)))
        (spit f (str/replace (slurp f) former (:git/sha pinned)))
        (update-fn dir path pinned)))))

(defn pin-project!
  "Pins each hephaistox dependency of the project `repo`, its sub projects included, on the head of its project in
  `projects`. Returns the pins moved, as `{repo sha}`."
  [{:keys [errorln]
    :as printers}
   projects
   repo]
  (latest/clear-cache!)
  (let [tree (canonical-tree projects)
        w (get-in projects [repo :dir])
        moved (atom {})
        pin! (fn [update-fn
                  dir
                  {:keys [dep-alias dep]
                   :as flat-dep}
                  file]
               (if-let [r (dep-repo tree dep-alias (:dir flat-dep))]
                 (let [sha (head (get-in projects [r :dir]))]
                   (when (or (:local/root dep) (not= sha (:git/sha dep))) (swap! moved assoc r sha))
                   (latest/pin printers (write-pin update-fn dep file) false dir flat-dep sha file))
                 (errorln (format "`%s` (%s) is not a project of the monorepo, left as is"
                                  dep-alias
                                  file))))]
    (doseq [d (maintenance/project-dirs printers w)
            flat-dep (monorepo-deps d printers)]
      (pin! (partial pd/update-deps-edn printers) d flat-dep "deps.edn"))
    (doseq [d (bb-dirs w)
            bb-dep (pd/bb-hephaistox-deps printers d)]
      (pin! (partial pd/update-bb-edn printers) d bb-dep "bb.edn"))
    @moved))

(defn- changed-files
  "The files of `w` changed and not committed, new ones included."
  [w]
  (->> (concat (str/split-lines (:out (git w "diff" "--name-only" "HEAD")))
               (str/split-lines (:out (git w "ls-files" "--others" "--exclude-standard"))))
       (remove str/blank?)
       distinct))

(defn format-changed!
  "Formats with zprint the clojure and edn files changed in `w`, as `bb format` would."
  [w]
  (doseq [f (changed-files w)
          :when (re-find #"\.(edn|clj|cljc|cljs)$" f)]
    (ship/sh w "zprint" "-w" f)))

(defn commit-message
  "The message of the commit pinning `moved` (`{repo sha}`), the shared files `copied?`, propagating `source`."
  [moved copied? source]
  (let [pins (str/join ", "
                       (for [[r sha] (sort moved)]
                         (str (str/replace r "_" "-") " " (subs sha 0 7))))]
    (str (cond
           (and (seq moved) copied?) (str "Épinglages : " pins ", fichiers partagés recopiés")
           (seq moved) (str "Épinglages : " pins)
           :else "Fichiers partagés recopiés")
         "\n\nbb propagate "
         source)))

(defn- has-task?
  [w task]
  (let [f (fs/path w "bb.edn")]
    (boolean (when (fs/exists? f)
               (try (contains? (:tasks (edn/read-string (slurp (str f)))) (symbol task))
                    (catch Exception _ false))))))

(defn github-repo
  "The `owner/name` of the github repo of `repo-dir`, `nil` when its origin is not on github."
  [repo-dir]
  (some->> (:out (git repo-dir "remote" "get-url" "origin"))
           (re-find #"github\.com[:/](.+?)(?:\.git)?$")
           second))

(defn proposal-branch
  "The branch proposing to `target` what comes from `source`. Without a pull request, its name tells the checks where the
  commit goes (auto-build:REQ-MNT-011)."
  [source target]
  (str (if (= "main" target) "ship/propagate-" "propagate/") source))

(defn- install-npm!
  "Installs in the worktree `w` the npm packages its tests need, when it locks some: a new worktree has none. Returns
  `false` if they can't be."
  [{:keys [normalln]} w]
  (or (not (fs/exists? (fs/path w "package-lock.json")))
      (do (normalln "Packages: npm ci")
          (zero? (:exit (p/shell {:dir w
                                  :continue true}
                                 "npm" "ci"
                                 "--no-audit" "--no-fund"))))))

(defn tested-here?
  "Is a project tested on this computer before its push? When `--check` asks for it, or for an adaptation, `branch?`, that
  no chain tests on its branch: `gh`, its github repo, is `nil`."
  [check? branch? gh]
  (boolean (or check? (and branch? (nil? gh)))))

(defn- process-project
  "Prepares the commit of the project `repo` and pushes it on a branch proposing it, by a pull request when its target is
  not main. Its checks are not waited for, see [[deliver-proposals]]. A project whose remote is not on github, that
  checks nothing, has its target moved at once. A secret in what would be pushed stops it. Returns `{:status
  :proposed|:pushed|:up-to-date|:dry-run|:failed, :reason, :sha, :proposal}`."
  [{:keys [normalln errorln]
    :as printers}
   projects
   repo
   source
   {:keys [check? dry-run? checks]}]
  (let [{w :dir
         :keys [base target branch? error]}
        (get projects repo)]
    (if error
      {:status :failed
       :reason error}
      (let [gh (github-repo (get-in projects [repo :repo-dir]))
            test? (tested-here? check? branch? gh)
            moved (pin-project! printers projects repo)
            _ (shared/copy-beside! w)
            _ (format-changed! w)
            changed (changed-files w)
            copied? (some #(not (re-find #"(^|/)(deps|bb)\.edn$" %)) changed)
            proposal {:branch (proposal-branch source target)
                      :target target
                      :pr? (not= "main" target)
                      :checks (get checks repo ["Commit validation"])}]
        (when (seq changed)
          (git! w "add" "-A")
          (git! w "commit" "-q" "-m" (commit-message moved copied? source)))
        (cond
          (= base (head w)) {:status :up-to-date}
          dry-run? (do (normalln (git! w "log" "--stat" "--format=%h %s" (str base "..HEAD")))
                       {:status :dry-run
                        :sha (head w)})
          (and test? (not (has-task? w "gha"))) {:status :failed
                                                 :reason "no `gha` task to test it"}
          (and test? (not (install-npm! printers w))) {:status :failed
                                                       :reason
                                                       "its npm packages can't be installed"}
          (and test?
               (do (normalln "Tests: bb gha")
                   (not (zero? (:exit (p/shell {:dir w
                                                :continue true}
                                               "bb"
                                               "gha"))))))
          {:status :failed
           :reason "its tests fail"}
          gh (do (ship/open-proposal! printers w (head w) proposal)
                 {:status :proposed
                  :sha (head w)
                  :proposal proposal})
          (do (ship/refuse-secrets! w (str "refs/remotes/origin/" target) (head w))
              (ok? (git w "push" "-q" "origin" (str "HEAD:refs/heads/" target))))
          {:status :pushed
           :sha (head w)}
          :else (do (errorln "Push refused")
                    {:status :failed
                     :reason "push refused"}))))))

(defn late-repos
  "The repos of `graph` to update: those whose pins move (`moves?`), and those depending on them."
  [graph moves? repos]
  (into #{} (mapcat #(downstream graph %)) (filter moves? repos)))

(defn next-repos
  "The repos among `late` depending on no other one of them in `graph`, sorted: they can be updated now."
  [graph late]
  (sort (filter #(empty? (set/intersection (set (get graph %)) (disj late %))) late)))

(defn- late?
  "Has `repo` a pin behind the heads of `projects`, or an adaptation to deliver? Its worktree is left as it was."
  [printers projects repo]
  (let [{:keys [dir base]} (get projects repo)
        quiet (assoc printers :normalln (constantly nil) :errorln (constantly nil))
        moved (pin-project! quiet projects repo)]
    (git! dir "reset" "-q" "--hard")
    (boolean (or (seq moved) (not= base (head dir))))))

(defn- blocking
  "The first repo among those `repo` depends on in `graph` whose `results` stop it."
  [graph results repo]
  (some #(when (#{:failed :skipped} (get-in results [% :status])) %) (get graph repo)))

(defn prepare-all
  "The result of `(prepare! repo results)` for each repo of `order`, `results` being those of the repos of `graph` it
  depends on, prepared before it. The others are prepared at the same time, when `together?`; the output of each one is
  then printed at once, when it ends."
  [graph order together? prepare!]
  (let [lock (Object.)
        run (fn [ends repo]
              (let [ups
                    (into {} (keep (fn [r] (when-let [e (get ends r)] [r @e]))) (get graph repo))]
                (if together?
                  (let [out (java.io.StringWriter.)
                        result (binding [*out* out] (prepare! repo ups))]
                    (locking lock (print (str out)) (flush))
                    result)
                  (prepare! repo ups))))
        ends (reduce
              (fn [ends repo]
                (assoc ends repo (if together? (future (run ends repo)) (delay (run ends repo)))))
              {}
              order)]
    (into {} (map (fn [repo] [repo @(get ends repo)])) order)))

(defn deliver-proposals
  "Ends the `:proposed` ones of `results` (`{repo result}`), all at the same time, each after the repos of `graph` it
  depends on: `(close! repo result)` waits for its checks, then moves its target, `false` when that one moved meanwhile.
  Returns the `results`, `:pushed`, `:failed` or, when a repo it depends on did not move, `:skipped`."
  [graph results order close!]
  (let [ends (reduce
              (fn [ends repo]
                (let [result (get results repo)]
                  (assoc ends
                         repo
                         (if (not= :proposed (:status result))
                           (delay result)
                           (future
                            (let [ups (into {}
                                            (keep (fn [r] (when-let [e (get ends r)] [r @e])))
                                            (get graph repo))]
                              (if-let [r (blocking graph ups repo)]
                                {:status :skipped
                                 :reason (format "`%s` is not delivered, it stays on its branch" r)}
                                (try (if (close! repo result)
                                       (assoc result :status :pushed)
                                       {:status :failed
                                        :reason (str (get-in result [:proposal :target])
                                                     " moved meanwhile, run it again")})
                                     (catch Exception e
                                       {:status :failed
                                        :reason (ex-message e)})))))))))
              {}
              order)]
    (update-vals ends deref)))

;; ********************************************************************************
;; Watch
;; ********************************************************************************

(def not-awaited
  "The workflows, by their name, nothing waits for: they follow a commit and hold nothing back."
  #{"Documentation"})

(def watch-minutes "How long [[watch-runs]] waits for the CI, at most." 40)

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
      (#{"--branch" "-b"} a) (recur (rest more) (assoc res :branch (first more)))
      (#{"--check" "-c"} a) (recur more (assoc res :check? true))
      (#{"--except" "-e"} a) (recur (rest more) (update res :except (fnil conj #{}) (first more)))
      (#{"--only" "-o"} a) (recur (rest more) (update res :only (fnil conj #{}) (first more)))
      (= "--dry-run" a) (recur more (assoc res :dry-run? true))
      (#{"--sequence" "-s"} a) (recur more (assoc res :sequence? true))
      :else (recur more (update res :projects (fnil conj []) a)))))

(defn propagate
  "Propagates the change of `source` in the monorepo at `root` (see the namespace). Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]
    :as printers}
   root
   source
   {:keys [branch except only sequence? check?]
    :as opts}]
  (let [config (read-config root)
        opts (assoc opts :checks (:checks config))
        repos (filter #(and (some (fn [f] (fs/exists? (fs/path root % f))) ["deps.edn" "bb.edn"])
                            (or (nil? (:projects config)) (some #{%} (:projects config))))
                      (local-repos root))
        unknown (first (remove (set repos) (concat [source] except only)))
        sites (set (:sites config))
        absent (remove (set (concat repos except)) (:projects config))
        repos (remove (set except) repos)]
    (cond
      (or unknown (contains? except source) (some (set except) only))
      (do (errorln "Unknown project" (uri-str (or unknown source))
                   "- choose one among:" (str/join ", " repos))
          1)
      (some sites (cons source only))
      (do (errorln (uri-str (some sites (cons source only)))
                   "is a static site: deliver it from its directory, by `bb claude-ship`")
          1)
      :else
      (let [{:keys [projects]
             :as tree}
            (make-tree printers root config repos source branch)
            graph (into {} (for [r (keys projects)] [r (upstreams printers projects r)]))
            followers (downstream graph source)
            plan (layers graph (remove sites followers))
            lates (->> (disj followers source)
                       (mapv (fn [r] (future (when (late? printers projects r) r))))
                       (into #{} (keep deref)))
            late (into #{} (remove sites) (late-repos graph lates followers))
            chosen (cond
                     only (conj only source)
                     sequence? (set (apply concat plan))
                     :else (conj (set (next-repos graph late)) source))
            order (filter chosen (apply concat plan))
            _ (title "Propagation of" source)
            ;; told, not failing: a project can be allowed and not cloned on this computer
            _ (when (seq absent)
                (errorln "Not cloned here, they keep their pins:" (str/join ", " absent)))
            _ (normalln "Layers:" (str/join " → " (map #(str/join ", " %) plan)))
            _ (normalln "Now:" (str/join ", " order))
            results (prepare-all
                     graph
                     order
                     ;; their tests would share the computer
                     (not check?)
                     (fn [repo results]
                       (subtitle (format "%s (%s)" repo (get-in projects [repo :target])))
                       (let [blocked (blocking graph results repo)
                             awaited (first (sort (set/intersection (set (get graph repo))
                                                                    (set/difference late chosen))))
                             result
                             (cond
                               blocked {:status :skipped
                                        :reason (format "`%s` is not pushed" blocked)}
                               awaited {:status :skipped
                                        :reason (format "`%s` has to be updated first" awaited)}
                               :else (try (process-project printers projects repo source opts)
                                          (catch Exception e
                                            {:status :failed
                                             :reason (ex-message e)})))]
                         (case (:status result)
                           :pushed (normalln "Pushed" (uri-str (subs (:sha result) 0 7)))
                           :proposed (normalln "Proposed" (uri-str (subs (:sha result) 0 7))
                                               "on" (uri-str (get-in result [:proposal :branch])))
                           :up-to-date (normalln "Already up to date")
                           :dry-run (normalln "Not pushed (--dry-run)")
                           (errorln (name (:status result)) "-" (:reason result)))
                         result)))
            _ (when (some #(= :proposed (:status %)) (vals results))
                (subtitle "Delivery, each once its checks succeeded and its dependencies moved"))
            results (deliver-proposals graph
                                       results
                                       order
                                       (fn [repo {:keys [sha proposal]}]
                                         (ship/close-proposal!
                                          ;; several projects print at the same time
                                          (update printers :normalln #(partial % (str repo ":")))
                                          (get-in projects [repo :dir])
                                          sha
                                          proposal)))
            pushed (for [[repo {:keys [status sha]}] results
                         :when (= :pushed status)
                         :let [repo-dir (get-in projects [repo :repo-dir])
                               gh (github-repo repo-dir)]]
                     {:repo repo
                      :dir repo-dir
                      :sha sha
                      :gh gh})
            failed? (some #(#{:failed :skipped} (:status %)) (vals results))]
        (title "Propagation of" source "is done")
        (doseq [{:keys [repo sha gh]} pushed]
          (normalln
           (format "%-10s %s" repo (if gh (str "https://github.com/" gh "/commit/" sha) sha))))
        (doseq [[repo {:keys [status reason]}] results
                :when (#{:failed :skipped} status)]
          (errorln (format "%-10s %s: %s" repo (name status) reason)))
        (let [left (into #{}
                         (remove #(#{:pushed :up-to-date :dry-run} (get-in results [% :status])))
                         late)
              sites-left (sort (filter sites lates))]
          (when (seq left)
            (normalln (str "Next, once these are tried, by the same command: "
                           (str/join ", " (next-repos graph left)))))
          (when (seq sites-left)
            (normalln
             (str
              "Static sites, each from its directory, `bb deps` and `bb copy`, then `bb claude-ship`: "
              (str/join ", " sites-left))))
          (when (and (empty? left) (empty? sites-left)) (normalln "Every project is up to date")))
        (if failed?
          (normalln
           "Worktrees kept in"
           (uri-str (:dir tree))
           "- once looked at, remove them with `git worktree remove --force <dir>` in each repo")
          (remove-tree tree))
        (if (and (not failed?) (or (not-any? :gh pushed) (watch-runs printers pushed))) 0 1)))))

(defn run
  "`bb propagate <project> [--sequence] [--branch <name>] [--except <project>] [--only <project>] [--check] [--dry-run]`."
  [{:keys [errorln]
    :as printers}
   cli-args]
  (let [{:keys [projects]
         :as opts}
        (parse-args cli-args)]
    (if (= 1 (count projects))
      (propagate printers "." (first projects) opts)
      (do
        (errorln
         "Usage: bb propagate <project> [--sequence] [--branch <name>] [--except <project>] [--only <project>] [--check] [--dry-run]")
        2))))
