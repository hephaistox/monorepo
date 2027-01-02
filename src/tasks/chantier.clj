(ns tasks.chantier
  "Runs a task in every project of a chantier: `bb chantier <task> <name>`, or `bb <task>` in its directory, whose `bb.edn` comes back
  here. They are the clones its `chantier.edn` declares (`auto-build.project.chantier`), developed together. auto-build, when it is one
  of them, is the local one: `bb` loads it before any task, so no task of a project can choose it.

  `bb chantier la` runs `bb la --keep --pins` in each project, after those it depends on. All that happens in a project is done by
  that command: only the order, what stops and the report are here. `bb chantier prod` then puts the applications and the
  static sites in production, by their own `bb prod`.

  The monorepo, when it is one of the projects, is delivered after them all, then the root, where the commands run, is moved to
  the commit delivered."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [babashka.fs                 :as fs]
   [babashka.process            :as p]
   [clojure.edn                 :as edn]
   [clojure.set                 :as set]
   [clojure.string              :as str]
   [tasks.chantier-close        :as chantier-close]
   [tasks.chantier-list         :as chantier-list]
   [tasks.chantier-open         :as chantier-open]
   [tasks.chantier-rules        :as chantier-rules]
   [tasks.clones                :as clones]
   [tasks.decisions             :as decisions]
   [tasks.la                    :as la]
   [tasks.propagate             :as propagate]
   [tasks.status                :as status]
   [tasks.trials                :as trials]))

(def delivering
  "The tasks that publish, refused, and why. `la` and `prod` are apart, see [[deliver-chantier]] and
  [[promote-chantier]]."
  {"deploy" "publishes a version: `bb prod <version>` in the directory of the project"
   "propagate"
   "is not for a chantier: `bb la --go` there gives each of its projects the last versions of the others; for the projects out of it, run `bb propagate <project>` at the root of the monorepo"})

(defn parse-args
  "`<task> <name>`, the name of a chantier, then `--only <project>`, given any number of times, then the arguments of the task:
  `{:task :chantier :only :args}`."
  [[task chantier & args]]
  (loop [[a b & more :as args] args
         only #{}]
    (if (#{"--only" "-o"} a)
      (recur more (conj only b))
      {:task task
       :chantier chantier
       :only only
       :args (vec args)})))

(defn- project-name [dir] (str (fs/file-name dir)))

(defn- graph-of
  "What each project of `chantier` depends on, by the names of their directories."
  [printers {:keys [projects]}]
  (let [trees (into {} (map (fn [dir] [(project-name dir) {:dir dir}])) (vals projects))]
    (into {} (map (fn [repo] [repo (propagate/upstreams printers trees repo)])) (keys trees))))

(defn- dirs-of [{:keys [projects]}] (into {} (map (juxt project-name identity)) (vals projects)))

(defn read-chantier
  "The chantier in `dir`, as `auto-build.project.chantier` reads it, its socle among its projects: it is one to try and deliver too."
  [dir]
  (let [{:keys [projects socle]
         :as chantier}
        (build-chantier/read-file (str (fs/canonicalize (fs/path dir build-chantier/filename))))]
    (cond-> chantier
      (and socle (not-any? #{socle} (vals projects)))
      (assoc-in [:projects (symbol (str "com.github." clones/organization) (project-name socle))]
       socle))))

(defn ordered
  "The directories of the projects of `chantier`, each after those it depends on, the monorepo the last."
  [printers chantier]
  (let [graph (graph-of printers chantier)
        {last-one true
         others false}
        (group-by #(= clones/monorepo %) (apply concat (propagate/layers graph (keys graph))))]
    (map (dirs-of chantier) (concat others last-one))))

(defn local-env
  "What makes `bb`, and the tasks it starts, load the auto-build of `chantier` before the one pinned; empty when it is
  not in it. `BABASHKA_CLASSPATH` would replace the `:paths` and the `:deps` of the project instead."
  [{:keys [projects]}]
  (if-let [dir (get projects build-chantier/auto-build-lib)]
    {"BABASHKA_PRELOADS" (str (System/getenv "BABASHKA_PRELOADS")
                              " "
                              (pr-str (list 'babashka.classpath/add-classpath
                                            (str (fs/path dir "src")))))}
    {}))

(defn- git-answer
  "What `git` answers to `args` in `dir`, trimmed; `nil` when it fails."
  [dir & args]
  (let [{:keys [exit out]} (apply p/shell
                                  {:dir dir
                                   :out :string
                                   :err :string
                                   :continue true}
                                  "git"
                                  args)]
    (when (zero? exit) (str/trim out))))

(defn misplaced
  "Why the clone in `dir`, that receives its commits on `target`, is not where the chantier wants it, `nil` when it is: on
  its `branch`, or on `target`, without a commit to deliver when the chantier has a `branch`. A directory out of git is
  not judged. The remote is taken as it was last read."
  [dir target branch]
  (when-let [current (git-answer dir "branch" "--show-current")]
    (cond
      (= "" current) "on no branch"
      (= branch current) nil
      (not= target current) (str "on `" current "`, not on `" (or branch target) "`")
      (and branch
           (not (#{nil "0"} (git-answer dir "rev-list" "--count" (str "origin/" target "..HEAD")))))
      (str "commits to deliver on `" target "`, to move to `" branch "`"))))

(defn- tell-misplaced!
  "Tells why each clone of `dirs`, `{name dir}`, is not where the chantier wants it, see [[misplaced]]. Returns their
  names."
  [{:keys [errorln]} config {:keys [branch]} dirs]
  (doall (for [[n dir] (sort dirs)
               :let [why (misplaced dir (propagate/target-branch config n) branch)]
               :when why]
           (do (errorln n "-" why) n))))

(defn- has-task?
  [dir task]
  (let [f (fs/path dir "bb.edn")]
    (and (fs/exists? f) (contains? (:tasks (edn/read-string (slurp (str f)))) (symbol task)))))

(defn- run-in
  "Runs `task` in `dir`, the project `n`: `:ok`, `:failed`, or `:without` when it has no such task."
  [{:keys [title]} n dir env task args]
  (if-not (has-task? dir task)
    :without
    (do (title (str n ": bb " task))
        (if (zero? (:exit (apply p/shell
                                 {:continue true
                                  :dir dir
                                  :extra-env env}
                                 "bb"
                                 task
                                 args)))
          :ok
          :failed))))

;; ********************************************************************************
;; *** Delivery
;; ********************************************************************************

(defn delivery-graph
  "The `graph` of the projects, the `socle` before all of them: their checks on GitHub read the one published. It keeps
  its own pins, so it waits for none."
  [graph socle]
  (if (contains? graph socle) (assoc (update-vals graph #(conj (set %) socle)) socle #{}) graph))

(defn- git-lines
  [dir & args]
  (let [{:keys [exit out err]} (apply p/shell
                                      {:dir dir
                                       :out :string
                                       :err :string
                                       :continue true}
                                      "git"
                                      args)]
    (when-not (zero? exit)
      (throw (ex-info (str "git " (str/join " " args) " in " dir ": " err) {})))
    (remove str/blank? (str/split-lines out))))

(defn read-state
  "What the project in `dir` has to deliver to its branch `target`: `{:work}`, its commits, and `:out`, why this command
  does not deliver it, or `:dirty?`."
  [dir target]
  (if-not (has-task? dir "la")
    {:out "no task `la`, its auto-build is too old"}
    (do (git-lines dir "fetch" "-q" "origin")
        {:dirty? (boolean (seq (git-lines dir "status" "--porcelain")))
         :work (git-lines dir "log" "--format=%h %s" (str "origin/" target "..HEAD"))})))

(defn blocked-by
  "For each project of `graph` depending, through others or not, on one of `stopped`: that one."
  [graph stopped]
  (into {} (for [s (sort stopped) r (propagate/downstream graph s) :when (not (stopped r))] [r s])))

(defn- bb!
  "Runs `bb` with `task` and `args` in `dir`, its output in the file `log`; does it succeed?"
  [dir env task args log]
  (fs/create-dirs (fs/parent log))
  (zero? (:exit (apply p/shell
                       {:continue true
                        :dir dir
                        :extra-env env
                        :out (fs/file log)
                        :err :out}
                       "bb"
                       task
                       args))))

(defn deliver-chantier
  "`bb chantier la`: tells what each project of the `chantier` in `dir` would deliver, and with `go?`, once
  asked, delivers them all at the same time, each as soon as those it depends on are pushed, see [[tasks.la/deliver-all!]]: its own
  `bb la` runs its fast tests, GitHub the others. `only`, when not empty, restricts it to these projects. Nothing leaves when a
  project did not classify a rule of the socle delivered, see [[tasks.chantier-rules]]. Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]
    :as printers}
   root
   dir
   {:keys [projects socle]
    :as chantier}
   only
   go?]
  (let [config (propagate/read-config root)
        dirs (dirs-of chantier)
        named (project-name dir)
        socle (some-> socle
                      project-name)
        graph (delivery-graph (graph-of printers chantier) socle)
        chosen (if (seq only) only (set (keys graph)))
        states (->> chosen
                    (mapv
                     (fn [r] [r (future (read-state (dirs r) (propagate/target-branch config r)))]))
                    (into {} (map (fn [[r state]] [r @state]))))
        out (into {} (keep (fn [[r state]] (when-let [why (:out state)] [r why]))) states)
        out (merge out
                   (update-vals (select-keys (blocked-by graph (set (keys out))) chosen)
                                #(str "waits for " %)))
        ready (set/difference chosen (set (keys out)))
        site? (set (:sites config))
        ;; what is shown in order: the sites, then the monorepo, whose code delivers them all
        order (->> (concat (map #(remove (conj site? clones/monorepo) %)
                                (propagate/layers graph (keys graph)))
                           [(sort (filter site? (keys graph)))
                            (filter #{clones/monorepo} (keys graph))])
                   (map #(filter ready %))
                   (remove empty?))
        dirty (sort (filter #(get-in states [% :dirty?]) ready))
        env (local-env chantier)]
    (title "What the chantier delivers, in this order")
    (doseq [r (apply concat order)
            :let [work (get-in states [r :work])]]
      (subtitle r (str "(" (propagate/target-branch config r) ")"))
      (doseq [c work] (normalln c))
      (when (empty? work)
        (normalln (if (= r socle) "Nothing" "Nothing but the last versions of the others"))))
    (doseq [[r why] (sort out)] (normalln "Not delivered:" r "-" why))
    (cond
      (empty? ready) (do (errorln "Nothing can be delivered") 1)
      (seq (tell-misplaced! printers config chantier (select-keys dirs ready)))
      (do (errorln "Clones not on the branch of the chantier, nothing is delivered") 1)
      (seq dirty) (do (errorln "Changes not committed, nothing is delivered:" (str/join ", " dirty))
                      1)
      (and (seq (get-in states [socle :work]))
           (ready socle)
           (chantier-rules/tell-blocked!
            printers
            (chantier-rules/blocked root config dirs ready (dirs socle))))
      (do (errorln "Each project would refuse them at once, nothing is delivered:"
                   (uri-str "bb socle")
                   "in each gives the entries to write")
          1)
      (not go?) (do (normalln "Nothing is delivered yet. Once agreed:"
                              (uri-str (str "bb chantier la " named " --go")))
                    0)
      :else
      (let [log #(str (fs/path dir "target" (str % ".log")))
            libs (into {} (map (fn [[lib dir]] [(project-name dir) lib])) projects)
            ;; several are delivered at the same time: a line of one is not cut by another
            say! (fn [print! & texts] (locking root (apply print! texts)))
            _ (doseq [left (la/stop-left! (fs/path dir "target"))]
                (normalln "Stopped, left by a command killed:" (uri-str left)))
            _ (title "Delivery")
            results
            (la/deliver-all!
             graph
             (apply concat order)
             ;; the checks of the others read the socle published; the monorepo pins auto-build, and no project depends on it
             {:published (set [socle])
              :lasts #{clones/monorepo}
              :on-interrupt (partial la/tell-interrupted! printers)}
             (fn [r shas pushed! stopped?]
               ;; the socle keeps its pins: without a commit, it has nothing to deliver
               (if (and (= r socle) (empty? (get-in states [r :work])))
                 :delivered
                 (let [told ;; read by the project, from its own directory
                       (fs/path (fs/canonicalize dir) "target" (str r ".pushed"))
                       _ (fs/delete-if-exists told)
                       pins (mapcat (fn [[u sha]] ["--pin" (str (libs u) "=" sha)]) (sort shas))
                       ;; the socle runs the auto-build it pins, and nothing waits for its push
                       args (if (= r socle)
                              ["--keep"]
                              (concat ["--keep" "--pins"] pins ["--pushed" (str told)]))
                       _ (say! normalln r "- being delivered, followed in" (uri-str (log r)))
                       result (la/deliver!
                               {:dir (dirs r)
                                :env (if (= r socle) {} env)
                                :args args
                                :log (log r)
                                :told told
                                :site? (site? r)
                                :address (get-in config [:local-addresses r])}
                               (fn [sha]
                                 (say! normalln r "- pushed," (subs sha 0 (min 7 (count sha))))
                                 (when (and (libs r) (< 1 (count (propagate/downstream graph r))))
                                   (la/fetch-lib! (libs r) sha))
                                 (pushed! sha))
                               stopped?)]
                   (case result
                     :delivered (say! normalln r "- delivered")
                     :failed (say! errorln
                                   r
                                   "- failed:" (propagate/failure-reason (slurp (log r)))
                                   "- see" (uri-str (log r)))
                     (say! errorln r "- stopped, one it depends on failed"))
                   result))))
            by-result (update-vals (group-by val results) #(str/join ", " (sort (map key %))))
            online (sort (filter #(and (= :delivered (results %))
                                       (= "la" (propagate/target-branch config %)))
                                 (keys results)))
            done? (and (empty? only) (every? #{:delivered} (vals results)) (empty? out))]
        (title "Chantier: what is delivered")
        (when-let [ok (:delivered by-result)] (normalln "Delivered:" ok))
        (when-let [failed (:failed by-result)] (errorln "Failed:" failed))
        (when-let [skipped (:skipped by-result)]
          (errorln "Not delivered, one they depend on failed:" skipped))
        (doseq [[r why] (sort out)] (normalln "Not delivered:" r "-" why))
        ;; before the trials, that may be left by Ctrl-C
        (when (= :delivered (results clones/monorepo)) (clones/update-root! printers root))
        (trials/try-all!
         printers
         (keep (fn [r]
                 (trials/to-try (dirs r)
                                {:name r
                                 :target (propagate/target-branch config r)
                                 :site? (site? r)
                                 :address (get-in config [:local-addresses r])
                                 :log
                                 (str (fs/path (fs/canonicalize dir) "target" (str r "-trial.log")))
                                 :reason (when (site? r) (la/not-started (slurp (log r))))}))
               online))
        (when (seq online)
          (normalln (str "Once tried and agreed, `bb chantier prod " named "`:")
                    (str/join ", " online)))
        (if done?
          (normalln "All is delivered")
          (normalln "Run again, the command goes on with what is left"))
        (if (every? #{:delivered} (vals results)) 0 1)))))

(defn promote-chantier
  "`bb chantier prod`: tells what production would get of each application and static site of the `chantier` in `dir`,
  and with `go?`, puts them there, all at the same time, each by its own `bb prod`. A library or a tool needs a version:
  it is only named. `only`, when not empty, restricts it to these projects, one with nothing new included: its
  deployment may have failed. Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]} root dir chantier only go?]
  (let [config (propagate/read-config root)
        dirs (dirs-of chantier)
        chosen (sort (if (seq only) only (keys dirs)))
        ;; both were tried on `la`: the one of a site is this computer
        promoted? #(= "la" (propagate/target-branch config %))
        {online true
         versioned false}
        (group-by promoted? chosen)
        ;; used from their branch, the socle and the monorepo have no version
        versioned (remove (set (:used-from-branch config)) versioned)
        works (->> online
                   (mapv (fn [r] [r
                                  (future (git-lines (dirs r) "fetch" "-q" "origin")
                                          (git-lines (dirs r)
                                                     "log"
                                                     "--format=%h %s"
                                                     "origin/main..origin/la"))]))
                   (mapv (fn [[r work]] [r @work])))
        ready (for [[r work] works :when (or (seq work) (seq only))] r)
        log #(str (fs/path dir "target" (str % "-prod.log")))]
    (title "What production would get")
    (doseq [[r work] works]
      (subtitle r)
      (run! normalln work)
      (when (empty? work) (normalln "Nothing new")))
    (when (seq versioned)
      (normalln "To release with a version, `bb prod <version>` in the directory of each:"
                (str/join ", " versioned)))
    (cond
      (empty? ready) (do (normalln "Nothing to put in production") 0)
      (not go?) (do (normalln "Nothing is in production yet. Once tried and agreed:"
                              (uri-str (str "bb chantier prod " (project-name dir) " --go")))
                    0)
      :else (let [_ (title "Production")
                  runs (mapv (fn [r]
                               (normalln r "- followed in" (uri-str (log r)))
                               [r (future (bb! (dirs r) {} "prod" [] (log r)))])
                             ready)
                  failed (doall (for [[r ok] runs :when (not @ok)] r))]
              (when-let [done (seq (remove (set failed) ready))]
                (normalln "In production:" (str/join ", " done)))
              (doseq [r failed] (errorln r "- failed, see" (uri-str (log r))))
              (if (seq failed) 1 0)))))

(defn- run-everywhere
  "Runs `task` with `args` in the projects of `chantier`, or those of `only`, every one even when another has failed. Returns an
  exit code."
  [{:keys [title normalln errorln]
    :as printers}
   root
   chantier
   only
   task
   args]
  (let [env (local-env chantier)
        _ (when (seq env) (normalln "auto-build in local too"))
        chosen (for [[n dir] (map (juxt project-name identity) (ordered printers chantier))
                     :when (or (empty? only) (only n))]
                 [n dir])
        ;; before, not to be lost in what the tasks print, and after, to be seen
        tell! #(tell-misplaced! printers (propagate/read-config root) chantier (into {} chosen))
        _ (tell!)
        results (doall (for [[n dir] chosen] [n (run-in printers n dir env task args)]))
        by-result (update-vals (group-by second results) #(str/join ", " (map first %)))]
    (title "Chantier: bb" task)
    (when-let [ok (:ok by-result)] (normalln "Successful:" ok))
    (when-let [without (:without by-result)] (normalln "Without this task:" without))
    (when-let [failed (:failed by-result)] (errorln "Failed:" failed))
    (tell!)
    (if (or (:failed by-result) (not (:ok by-result))) 1 0)))

(defn- run-task
  "Runs the task of `cli-args` in a chantier of the monorepo in `root`, see [[parse-args]]. Returns an exit code."
  [{:keys [errorln uri-str]
    :as printers}
   root
   cli-args]
  (let [{:keys [only task args]
         named :chantier}
        (parse-args cli-args)
        dir (clones/chantier-dir root (str named))
        chantier (when dir (read-chantier dir))
        names (set (map project-name (vals (:projects chantier))))]
    (cond
      (nil? task) (do (errorln "Which task? `bb chantier <task> <name> [--only <project>]`") 2)
      (delivering task) (do (errorln (uri-str task) (delivering task)) 2)
      (nil? chantier) (do (errorln "No chantier"
                                   (str "`" named "`,")
                                   (if-let [open (seq (clones/chantiers root))]
                                     (str "those open are: " (str/join ", " open))
                                     "none is open"))
                          1)
      (and (#{"la" "prod"} task) (not (#{[] ["--go"]} args)))
      (do (errorln (str "`bb chantier "
                        task
                        " "
                        named
                        "` shows what would leave, `bb chantier "
                        task
                        " "
                        named
                        " --go` does it"))
          2)
      (not-every? names only) (do (errorln "Not in the chantier:"
                                           (str/join ", " (sort (map str (remove names only))))
                                           "- choose among" (str/join ", " (sort names)))
                                  2)
      (= "la" task) (deliver-chantier printers root dir chantier only (= ["--go"] args))
      (= "prod" task) (promote-chantier printers root dir chantier only (= ["--go"] args))
      (= "decisions" task) (decisions/run printers
                                          root
                                          args
                                          {:chantier named
                                           :dir dir
                                           :dirs (cond-> (dirs-of chantier)
                                                   (seq only) (select-keys only))})
      (= "status" task) (status/run printers
                                    root
                                    named
                                    (cond-> (dirs-of chantier)
                                      (seq only) (select-keys only)))
      :else (run-everywhere printers root chantier only task args))))

(defn prepare-review!
  "Prepares the review of every chantier open in `root`, see [[tasks.decisions]], once one was opened, completed, delivered or closed.
  It is told when it fails, and what was done just before still is."
  [{:keys [title normalln errorln]
    :as printers}
   root]
  (title "Review page")
  (let [silent (fn [& _])
        why (try (when-not (= 0
                              (decisions/run (merge printers
                                                    {:title silent
                                                     :subtitle silent
                                                     :normalln silent})
                                             root
                                             []))
                   "see above")
                 (catch Exception e (or (ex-message e) (str (class e)))))]
    (if why
      (errorln "Not prepared:" why "- run `bb decisions` at the root")
      (normalln
       "Its files are ready in `target/decisions`, at the root: ask Claude to put them in the page"))))

(defn- changes-review?
  "Do these `cli-args` change what there is to review?"
  [cli-args]
  (or (contains? #{"open" "add" "close"} (first cli-args))
      (and (= "la" (first cli-args)) (some #{"--go"} cli-args))))

(defn- run-command
  [printers root cli-args]
  (cond
    (chantier-open/usage (first cli-args))
    (chantier-open/run printers root (first cli-args) (rest cli-args))
    (= ["list"] cli-args) (chantier-list/run printers root)
    ;; a clone may be missing, and there is nothing else to say
    (and (= "close" (first cli-args)) (= 2 (count cli-args)))
    (chantier-close/run printers root (second cli-args))
    (= "close" (first cli-args)) (do ((:errorln printers) "bb chantier close <name>") 2)
    :else (run-task printers root cli-args)))

(defn run
  "`bb chantier`: opens a chantier or adds to it, see [[tasks.chantier-open]], lists them, see
  [[tasks.chantier-list]], closes one, see [[tasks.chantier-close]], or runs the task of `cli-args` in its
  projects, see [[run-task]]. What is to review is prepared when it changed, see [[prepare-review!]]. Returns an exit code."
  [printers root cli-args]
  (let [code (run-command printers root cli-args)]
    (when (and (= 0 code) (changes-review? cli-args)) (prepare-review! printers root))
    code))
