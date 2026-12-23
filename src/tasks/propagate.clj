(ns tasks.propagate
  "Propagates a change of a project to the projects depending on it, layer after layer of the topological order of
  the dependency graph (`deps.edn` files, sub projects included, and the `auto-build` pin of `bb.edn`).

  Each project is checked out in a worktree of its target branch on its remote, in a temporary directory laid out as
  the monorepo: the local checkouts and their branches are never touched. A project gets its hephaistox
  dependencies pinned on the commit just pushed by the projects it depends on, its shared files copied from them
  (`ext_src.edn`), one commit, then a push on its target branch, `main`; an application gets it on `la`, by a pull
  request, once its checks succeeded. The next layer starts as soon as these commits are pushed, without waiting for
  the CI of the libraries.

  With `--branch <name>`, a project having that branch, the change itself or the adaptation a consumer needs, gets
  it rebased on its target branch before its pins; it is then tested locally (`bb gha`) and pushed only when its
  tests pass. With `--check`, every project is. A project not pushed keeps its former pins, so it still works; the
  projects depending on it are skipped."
  (:require
   [auto-build.os.cmd          :as build-cmd]
   [auto-build.project.cfg-mgt :refer [extract-project local-repos]]
   [auto-build.project.deps    :as pd]
   [auto-build.tasks.ship      :as ship]
   [babashka.fs                :as fs]
   [babashka.process           :as p]
   [cheshire.core              :as json]
   [clojure.edn                :as edn]
   [clojure.set                :as set]
   [clojure.string             :as str]
   [tasks.common               :refer [monorepo-deps sub-project-dirs]]
   [tasks.latest               :as latest]))

;; ********************************************************************************
;; Shell
;; ********************************************************************************

(def ^:private max-lines "More lines than a command run here prints." 100000)

(defn- sh
  "Runs `args` in `dir`. Returns `{:ok? :out :err}`, `:out` trimmed."
  [dir & args]
  (let [{:keys [status out-stream err-stream]}
        (build-cmd/as-string (mapv build-cmd/quote-arg args) (str dir) max-lines max-lines)]
    {:ok? (= :success status)
     :out (str/trim (str/join "\n" out-stream))
     :err (str/join "\n" err-stream)}))

(defn- ok? [res] (:ok? res))

(defn- git [dir & args] (apply sh dir "git" args))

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
  each one receives its commits on, `:target-branches`, `main` for a project not listed."
  "resources/propagate.edn")

(defn read-config
  "The configuration of `bb propagate` in the monorepo at `root`, see [[config-file]]."
  [root]
  (let [f (fs/path root config-file)] (if (fs/exists? f) (edn/read-string (slurp (str f))) {})))

(defn target-branch
  "The branch `repo` receives its commits on."
  [config repo]
  (get-in config [:target-branches repo] "main"))

(defn project-dirs
  "The directory `dir` of a project and those of the sub projects it takes from its repo, transitively."
  [printers dir]
  (loop [[d & ds] [(str (fs/normalize dir))]
         done []]
    (cond
      (nil? d) done
      (some #{d} done) (recur ds done)
      :else (recur (concat ds (sub-project-dirs d printers)) (conj done d)))))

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

(defn- canonical-tree [projects] (update-vals projects #(str (fs/canonicalize (:dir %)))))

(defn upstreams
  "The repos of `projects` the project `repo` depends on."
  [printers projects repo]
  (let [tree (canonical-tree projects)
        w (get-in projects [repo :dir])]
    (-> (set (concat (for [d (project-dirs printers w)
                           {:keys [dep-alias dir]} (monorepo-deps d printers)]
                       (dep-repo tree dep-alias dir))
                     (for [{:keys [dep-alias]} (pd/bb-hephaistox-deps printers w)]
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
  [[checkout-project]]). A project whose target branch can't be fetched is left out. Returns `{:dir, :projects}`."
  [{:keys [errorln]} root config repos source branch]
  (let [dir (str (fs/create-temp-dir {:prefix "propagate"}))]
    (when (fs/exists? (fs/path root ".zprintrc"))
      (fs/copy (fs/path root ".zprintrc") (fs/path dir ".zprintrc")))
    {:dir dir
     :projects
     (into
      {}
      (for [repo repos
            :let [repo-dir (str (fs/canonicalize (fs/path root repo)))
                  target (target-branch config repo)]
            :when (or (and (ok? (git repo-dir "fetch" "-q" "origin"))
                           (has-ref? repo-dir (str "refs/remotes/origin/" target)))
                      (errorln (format "`%s`: no `origin/%s`, left out" repo target)))]
        [repo
         (checkout-project repo-dir (str (fs/path dir repo)) target (= repo source) branch)]))}))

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
                   (latest/pin printers update-fn false dir flat-dep sha file))
                 (errorln (format "`%s` (%s) is not a project of the monorepo, left as is"
                                  dep-alias
                                  file))))]
    (doseq [d (project-dirs printers w)
            flat-dep (monorepo-deps d printers)]
      (pin! (partial pd/update-deps-edn printers) d flat-dep "deps.edn"))
    (doseq [bb-dep (pd/bb-hephaistox-deps printers w)]
      (pin! (partial pd/update-bb-edn printers) w bb-dep "bb.edn"))
    @moved))

(defn copy-shared!
  "Copies the files the project `repo` shares with other projects, as its `ext_src.edn` lists them, from their
  project in `projects`, that is from the commit it is pinned on."
  [{:keys [errorln]} projects repo]
  (let [w (get-in projects [repo :dir])
        ext-src (fs/path w "ext_src.edn")]
    (when (fs/exists? ext-src)
      (doseq [[dep-alias {:keys [files]}] (edn/read-string (slurp (str ext-src)))
              :let [src-repo (alias-repo (keys projects) dep-alias)]
              file files
              :let [[from to] (if (string? file) [file file] file)
                    src (some-> src-repo
                                (as-> r (fs/path (get-in projects [r :dir]) from)))
                    dst (fs/path w to)]]
        (cond
          (not (and src (fs/exists? src)))
          (errorln (format "`%s` of `%s` not found, not copied" from dep-alias))
          (fs/directory? src) (do (fs/create-dirs dst)
                                  (fs/copy-tree src dst {:replace-existing true}))
          :else (do (some-> (fs/parent dst)
                            fs/create-dirs)
                    (fs/copy src dst {:replace-existing true})))))))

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
  (doseq [f (changed-files w) :when (re-find #"\.(edn|clj|cljc|cljs)$" f)] (sh w "zprint" "-w" f)))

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

(defn- push!
  "Pushes the head of `w` on `target`; when refused, as a commit arrived meanwhile, rebases on it and pushes again."
  [w target]
  (let [push #(ok? (git w "push" "-q" "origin" (str "HEAD:refs/heads/" target)))]
    (or (push)
        (and (ok? (git w "fetch" "-q" "origin" target))
             (or (ok? (git w "rebase" "-q" (str "refs/remotes/origin/" target)))
                 (do (git w "rebase" "--abort") false))
             (push)))))

(defn github-repo
  "The `owner/name` of the github repo of `repo-dir`, `nil` when its origin is not on github."
  [repo-dir]
  (some->> (:out (git repo-dir "remote" "get-url" "origin"))
           (re-find #"github\.com[:/](.+?)(?:\.git)?$")
           second))

(defn- process-project
  "Propagates to the project `repo`: pushed on its target branch, or, when it is not main, proposed there by a pull
  request, the target moved to that commit once its checks succeeded. Returns `{:status :pushed|:up-to-date|:dry-run|:failed, :reason, :sha}`."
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
      (let [moved (pin-project! printers projects repo)
            _ (copy-shared! printers projects repo)
            _ (format-changed! w)
            changed (changed-files w)
            copied? (some #(not (re-find #"(^|/)(deps|bb)\.edn$" %)) changed)]
        (when (seq changed)
          (git! w "add" "-A")
          (git! w "commit" "-q" "-m" (commit-message moved copied? source)))
        (cond
          (= base (head w)) {:status :up-to-date}
          dry-run? (do (normalln (git! w "log" "--stat" "--format=%h %s" (str base "..HEAD")))
                       {:status :dry-run
                        :sha (head w)})
          (and (or check? branch?) (not (has-task? w "gha"))) {:status :failed
                                                               :reason "no `gha` task to test it"}
          (and (or check? branch?)
               (do (normalln "Tests: bb gha")
                   (not (zero? (:exit (p/shell {:dir w
                                                :continue true}
                                               "bb"
                                               "gha"))))))
          {:status :failed
           :reason "its tests fail"}
          (and (not= "main" target) (github-repo (get-in projects [repo :repo-dir])))
          (if (ship/propose! printers
                             w
                             (head w)
                             {:branch (str "propagate/" source)
                              :target target
                              :pr? true
                              :checks (get checks repo ["Commit validation"])})
            {:status :pushed
             :sha (head w)}
            {:status :failed
             :reason (str target " moved meanwhile, run it again")})
          (push! w target) {:status :pushed
                            :sha (head w)}
          :else (do (errorln "Push refused")
                    {:status :failed
                     :reason "push refused"}))))))

;; ********************************************************************************
;; Watch
;; ********************************************************************************

(defn watch-runs
  "Waits until the workflow runs of the `pushed` commits are completed, at most 40 minutes. Returns `true` when none
  failed."
  [{:keys [normalln errorln]} pushed]
  (let [runs-of (fn [{:keys [gh sha]}]
                  (let [r (sh "." "gh"
                              "run" "list"
                              "-R" gh
                              "--commit" sha
                              "--json" "status,conclusion,workflowName,url")]
                    (if (ok? r) (json/parse-string (:out r) true) [])))
        watched (filter :gh pushed)]
    (normalln "Waiting for the CI of" (count watched) "commit(s)")
    (loop [n 0]
      (Thread/sleep 30000)
      (let [runs (for [c watched r (runs-of c)] (assoc r :repo (:repo c)))
            done? (and (every? #(seq (runs-of %)) watched)
                       (every? #(= "completed" (:status %)) runs))]
        (if (or done? (< 80 n))
          (do (doseq [{:keys [repo workflowName conclusion status url]} (sort-by :repo runs)]
                ((if (#{"success" "skipped" "neutral"} conclusion) normalln errorln)
                 (format "%-10s %-22s %s %s"
                         repo
                         workflowName
                         (if (= status "completed") conclusion status)
                         url)))
              (and done? (every? #(#{"success" "skipped" "neutral"} (:conclusion %)) runs)))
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
      (= "--dry-run" a) (recur more (assoc res :dry-run? true))
      (#{"--watch" "-w"} a) (recur more (assoc res :watch? true))
      :else (recur more (update res :projects (fnil conj []) a)))))

(defn propagate
  "Propagates the change of `source` in the monorepo at `root` (see the namespace). Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]
    :as printers}
   root
   source
   {:keys [branch watch?]
    :as opts}]
  (let [config (read-config root)
        opts (assoc opts :checks (:checks config))
        repos (filter #(and (some (fn [f] (fs/exists? (fs/path root % f))) ["deps.edn" "bb.edn"])
                            (or (nil? (:projects config)) (some #{%} (:projects config))))
                      (local-repos root))]
    (if-not (some #{source} repos)
      (do (errorln "Unknown project" (uri-str source) "- choose one among:" (str/join ", " repos))
          1)
      (let [{:keys [projects]
             :as tree}
            (make-tree printers root config repos source branch)
            graph (into {} (for [r (keys projects)] [r (upstreams printers projects r)]))
            plan (layers graph (downstream graph source))
            _ (title "Propagation of" source)
            _ (normalln "Layers:" (str/join " → " (map #(str/join ", " %) plan)))
            results (reduce
                     (fn [results repo]
                       (subtitle (format "%s (%s)" repo (get-in projects [repo :target])))
                       (let [blocked (some #(when (#{:failed :skipped} (get-in results [% :status]))
                                              %)
                                           (get graph repo))
                             result (if blocked
                                      {:status :skipped
                                       :reason (format "`%s` is not pushed" blocked)}
                                      (try (process-project printers projects repo source opts)
                                           (catch Exception e
                                             {:status :failed
                                              :reason (ex-message e)})))]
                         (case (:status result)
                           :pushed (normalln "Pushed" (uri-str (subs (:sha result) 0 7)))
                           :up-to-date (normalln "Already up to date")
                           :dry-run (normalln "Not pushed (--dry-run)")
                           (errorln (name (:status result)) "-" (:reason result)))
                         (assoc results repo result)))
                     {}
                     (apply concat plan))
            pushed (for [[repo {:keys [status sha]}] results
                         :when (= :pushed status)
                         :let [gh (github-repo (get-in projects [repo :repo-dir]))]]
                     {:repo repo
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
        (if failed?
          (normalln
           "Worktrees kept in"
           (uri-str (:dir tree))
           "- once looked at, remove them with `git worktree remove --force <dir>` in each repo")
          (remove-tree tree))
        (if (and (not failed?) (or (not watch?) (empty? pushed) (watch-runs printers pushed)))
          0
          1)))))

(defn run
  "`bb propagate <project> [--branch <name>] [--check] [--dry-run] [--watch]`."
  [{:keys [errorln]
    :as printers}
   cli-args]
  (let [{:keys [projects]
         :as opts}
        (parse-args cli-args)]
    (if (= 1 (count projects))
      (propagate printers "." (first projects) opts)
      (do (errorln
           "Usage: bb propagate <project> [--branch <name>] [--check] [--dry-run] [--watch]")
          2))))
