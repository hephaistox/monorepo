(ns tasks.chantier
  "Runs a task in every project of the chantier, the projects developed together that `chantier.edn` declares, at the root
  of the monorepo (`auto-build.project.chantier`). auto-build, when it is one of them, is the local one: `bb` loads it
  before any task, so no task of a project can choose it.

  `bb chantier la` ends the chantier: it runs `bb la --keep --pins` in each project, after those it depends on. All that
  happens in a project is done by that command: only the order, what stops and the report are here. `bb chantier prod`
  then puts the applications and the static sites in production, by their own `bb prod`.

  The monorepo itself, [[root-name]], is part of the chantier: tested with the projects, delivered after them all."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [babashka.fs                 :as fs]
   [babashka.process            :as p]
   [clojure.edn                 :as edn]
   [clojure.set                 :as set]
   [clojure.string              :as str]
   [tasks.propagate             :as propagate]))

(def delivering
  "The tasks that publish, refused, and why. `la` and `prod` are apart, see [[deliver-chantier]] and
  [[promote-chantier]]."
  {"deploy" "publishes a version: `bb prod <version>` in the directory of the project"
   "propagate"
   "is done by `bb chantier la --go`: each project takes the last versions of the others"})

(def closed-file
  "What `chantier.edn` becomes once all is delivered: rename it to open the same chantier again."
  "chantier.closed.edn")

(defn parse-args
  "`--only <project>`, given any number of times before the task, then the task and its own arguments."
  [args]
  (loop [[a b & more :as args] args
         only #{}]
    (if (#{"--only" "-o"} a)
      (recur more (conj only b))
      {:only only
       :task (first args)
       :args (vec (rest args))})))

(def root-name
  "What the monorepo is called among the projects, for `--only` too: its directory has any name."
  "monorepo")

(defn- project-name [dir] (str (fs/file-name dir)))

(defn- graph-of
  "What each project of `chantier` depends on, by the names of their directories."
  [printers {:keys [projects]}]
  (let [trees (into {} (map (fn [dir] [(project-name dir) {:dir dir}])) (vals projects))]
    (into {} (map (fn [repo] [repo (propagate/upstreams printers trees repo)])) (keys trees))))

(defn- dirs-of [{:keys [projects]}] (into {} (map (juxt project-name identity)) (vals projects)))

(defn ordered
  "The directories of the projects of `chantier`, each after those it depends on."
  [printers chantier]
  (let [graph (graph-of printers chantier)]
    (map (dirs-of chantier) (apply concat (propagate/layers graph (keys graph))))))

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

(defn- with-root
  "The `graph` of the projects and the monorepo: it pins auto-build, its checks read the `socle`, and none depends on
  it."
  [graph {:keys [projects]} socle]
  (assoc graph
         root-name
         (set (filter (set (keys graph))
                      [(some-> (get projects build-chantier/auto-build-lib)
                               project-name)
                       socle]))))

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

(defn- start-la!
  "Starts `bb la` with `args` in `dir`, its output in the file `log`."
  [dir env args log]
  (fs/create-dirs (fs/parent log))
  (apply p/process
         {:dir dir
          :extra-env env
          :in :inherit
          :out (fs/file log)
          :err :out}
         "bb"
         "la"
         args))

(defn fetch-lib!
  "Downloads the commit `sha` just pushed of `lib`: several projects pinning it at the same time would hinder each other in
  the cache of clojure. One that fails only leaves it to them."
  [lib sha]
  (p/shell {:continue true
            :dir (str (fs/create-temp-dir))
            :out :string
            :err :string}
           "clojure"
           "-Sdeps"
           (pr-str {:deps {lib {:git/url (str "https://github.com/hephaistox/" (name lib) ".git")
                                :git/sha sha}}})
           "-P"))

(def poll-ms "How long between two looks at a delivery that runs." 500)

(defn- follow!
  "Waits for the process `la`, that writes its commit in the file `told` once pushed: `(pushed! sha)` is then called. It is stopped once `(stopped?)`. Returns `:delivered`, `:failed`, or `:skipped` if stopped."
  [la told pushed! stopped?]
  (loop [told? false]
    (let [alive? (p/alive? la)
          sha (when (and (not told?) (fs/exists? told)) (not-empty (slurp (str told))))]
      (when sha (pushed! sha))
      (cond
        (not alive?) (if (zero? (:exit @la)) :delivered :failed)
        (stopped?) (do (p/destroy-tree la) @la :skipped)
        :else (do (Thread/sleep poll-ms) (recur (boolean (or told? sha))))))))

(defn deliver-all!
  "The result of each project of `order`: `:delivered`, `:failed`, or `:skipped` after one it depends on in `graph`. All
  are delivered at the same time, each as soon as those it depends on are pushed, or delivered for those of `published`;
  the ones of `lasts` once every other one is over. `(deliver! repo shas pushed! stopped?)` delivers one: `shas` are the
  commits of those it depends on, `{repo sha}`, it calls `(pushed! sha)` once its own is, and gives up when `(stopped?)`,
  one it depends on having failed."
  [graph order {:keys [published lasts]} deliver!]
  (let [pushed (into {} (map (juxt identity (fn [_] (promise)))) order)
        ends (into {} (map (juxt identity (fn [_] (promise)))) order)
        lost? #{:failed :skipped}
        one
        (fn [r]
          (let [ups (filter pushed (get graph r))
                stopped? (fn [] (some #(lost? (deref (ends %) 0 nil)) ups))]
            (when (contains? lasts r) (run! #(deref (ends %)) (remove (set lasts) order)))
            (let [shas
                  (into {} (map (fn [u] [u (if (published u) (do @(ends u) nil) @(pushed u))])) ups)
                  result
                  (try (if (stopped?)
                         :skipped
                         (deliver! r (into {} (filter val) shas) #(deliver (pushed r) %) stopped?))
                       (catch Exception _ :failed))]
              ;; the end first: those waiting for the push then see a failure
              (deliver (ends r) result)
              (deliver (pushed r) nil))))]
    (run! deref (mapv #(future (one %)) order))
    (update-vals ends deref)))

(defn deliver-chantier
  "`bb chantier la`: tells what each project of the `chantier` of `root` would deliver, and with `go?`, once
  asked, delivers them all at the same time, each as soon as those it depends on are pushed, see [[deliver-all!]]: its own
  `bb la` runs its fast tests, GitHub the others. The chantier is closed when nothing is left. `only`, when not empty, restricts it to these projects. Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]
    :as printers}
   root
   {:keys [projects socle]
    :as chantier}
   only
   go?]
  (let [config (propagate/read-config root)
        dirs (assoc (dirs-of chantier) root-name (str (fs/canonicalize root)))
        socle (some-> socle
                      project-name)
        graph (with-root (delivery-graph (graph-of printers chantier) socle) chantier socle)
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
        ;; what is shown in order: the sites, that wait for a trial, then the monorepo, whose code delivers them all
        order (->> (concat (map #(remove (conj site? root-name) %)
                                (propagate/layers graph (keys graph)))
                           [(sort (filter site? (keys graph))) [root-name]])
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
      (not go?)
      (do (normalln "Nothing is delivered yet. Once agreed:" (uri-str "bb chantier la --go")) 0)
      :else
      (let
        [log #(str (fs/path root "target" "chantier" (str % ".log")))
         libs (into {} (map (fn [[lib dir]] [(project-name dir) lib])) projects)
         ;; several are delivered at the same time: a line of one is not cut by another
         say! (fn [print! & texts] (locking root (apply print! texts)))
         _ (title "Delivery")
         results
         (deliver-all!
          graph
          (apply concat order)
          ;; the checks of the others read the socle published; `bb la` may rebase the monorepo, whose code runs here
          {:published (set [socle])
           :lasts #{root-name}}
          (fn [r shas pushed! stopped?]
            ;; the socle keeps its pins: without a commit, it has nothing to deliver
            (if (and (= r socle) (empty? (get-in states [r :work])))
              :delivered
              (let
                [told ;; read by the project, from its own directory
                 (fs/path (fs/canonicalize root) "target" "chantier" (str r ".pushed"))
                 _ (fs/delete-if-exists told)
                 pins (mapcat (fn [[u sha]] ["--pin" (str (libs u) "=" sha)]) (sort shas))
                 ;; the socle runs the auto-build it pins, and nothing waits for its push
                 args (if (= r socle)
                        ["--keep"]
                        (concat ["--keep" "--pins"] pins ["--pushed" (str told)]))
                 _ (say! normalln r "- being delivered, followed in" (uri-str (log r)))
                 _
                 (when (site? r)
                   (say!
                    normalln
                    r
                    "- opens in the browser once validated: when all sites are tried, press Enter once for each"))
                 result (follow! (start-la! (dirs r) (if (= r socle) {} env) args (log r))
                                 told
                                 (fn [sha]
                                   (say! normalln r "- pushed," (subs sha 0 (min 7 (count sha))))
                                   (when (and (libs r) (< 1 (count (propagate/downstream graph r))))
                                     (fetch-lib! (libs r) sha))
                                   (pushed! sha))
                                 stopped?)]
                (case result
                  :delivered (say! normalln r "- delivered")
                  :failed (say! errorln r "- failed, see" (uri-str (log r)))
                  (say! errorln r "- stopped, one it depends on failed"))
                result))))
         by-result (update-vals (group-by val results) #(str/join ", " (sort (map key %))))
         applications (filter #(= :delivered (results %)) (keys (:target-branches config)))
         sites (filter #(= :delivered (results %)) (:sites config))
         done? (and (empty? only) (every? #{:delivered} (vals results)) (empty? out))]
        (title "Chantier: what is delivered")
        (when-let [ok (:delivered by-result)] (normalln "Delivered:" ok))
        (when-let [failed (:failed by-result)] (errorln "Failed:" failed))
        (when-let [skipped (:skipped by-result)]
          (errorln "Not delivered, one they depend on failed:" skipped))
        (doseq [[r why] (sort out)] (normalln "Not delivered:" r "-" why))
        (when (seq applications)
          (normalln "To try on la, then, once agreed, `bb chantier prod`:"
                    (str/join ", " (sort applications))))
        (when (seq sites)
          (normalln "Validated, not online yet, once agreed `bb chantier prod`:"
                    (str/join ", " (sort sites))))
        (if done?
          (do (fs/move (fs/path root build-chantier/filename)
                       (fs/path root closed-file)
                       {:replace-existing true})
              (normalln "The chantier is closed, its file is now" (uri-str closed-file)))
          (normalln "The chantier stays open; run again, the command goes on with what is left"))
        (if (every? #{:delivered} (vals results)) 0 1)))))

(defn promote-chantier
  "`bb chantier prod`: tells what production would get of each application and static site of the `chantier` of `root`,
  and with `go?`, puts them there, all at the same time, each by its own `bb prod`. A library or a tool needs a version:
  it is only named. `only`, when not empty, restricts it to these projects, one with nothing new included: its
  deployment may have failed. Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]} root chantier only go?]
  (let [config (propagate/read-config root)
        dirs (dirs-of chantier)
        chosen (sort (if (seq only) only (keys dirs)))
        ;; an application was tried on `la`, a site is on the computer until then
        tried (fn [r]
                (cond
                  (some #{r} (:sites config)) "HEAD"
                  (= "la" (propagate/target-branch config r)) "origin/la"))
        {online true
         versioned false}
        (group-by (comp some? tried) chosen)
        works (->> online
                   (mapv (fn [r] [r
                                  (future (git-lines (dirs r) "fetch" "-q" "origin")
                                          (git-lines (dirs r)
                                                     "log"
                                                     "--format=%h %s"
                                                     (str "origin/main.." (tried r))))]))
                   (mapv (fn [[r work]] [r @work])))
        ready (for [[r work] works :when (or (seq work) (seq only))] r)
        log #(str (fs/path root "target" "chantier" (str % "-prod.log")))]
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
                              (uri-str "bb chantier prod --go"))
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

(defn run
  "Runs the task of `cli-args` in the projects of the chantier of the monorepo in `root`, every one even when another has
  failed. Returns an exit code."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root
   cli-args]
  (let [{:keys [only task args]} (parse-args cli-args)
        open-file (fs/path root build-chantier/filename)
        ;; delivered, the chantier is closed: it is then that it goes to production
        file
        (if (and (= "prod" task) (not (fs/exists? open-file))) (fs/path root closed-file) open-file)
        chantier (when (fs/exists? file) (build-chantier/read-file (str (fs/canonicalize file))))
        ;; the monorepo is neither an application nor a site, and its tests are the only task all share
        names (cond-> (set (map (comp str fs/file-name) (vals (:projects chantier))))
                (#{"la" "test"} task) (conj root-name))]
    (cond
      (nil? chantier) (do (errorln "No"
                                   (uri-str build-chantier/filename)
                                   "at the root of the monorepo - see the README to write it")
                          1)
      (nil? task) (do (errorln "Which task? `bb chantier [--only <project>] <task>`") 2)
      (delivering task) (do (errorln (uri-str task) (delivering task)) 2)
      (and (#{"la" "prod"} task) (not (#{[] ["--go"]} args)))
      (do
        (errorln
         (str "`bb chantier " task "` shows what would leave, `bb chantier " task " --go` does it"))
        2)
      (not-every? names only) (do (errorln "Not in the chantier:"
                                           (str/join ", " (sort (map str (remove names only))))
                                           "- choose among" (str/join ", " (sort names)))
                                  2)
      (= "la" task) (deliver-chantier printers root chantier only (= ["--go"] args))
      (= "prod" task) (promote-chantier printers root chantier only (= ["--go"] args))
      :else (let [env (local-env chantier)
                  _ (when (seq env) (normalln "auto-build in local too"))
                  chosen (for [[n dir] (concat (map (juxt project-name identity)
                                                    (ordered printers chantier))
                                               [[root-name (str (fs/canonicalize root))]])
                               :when (and (names n) (or (empty? only) (only n)))]
                           [n dir])
                  ;; before, not to be lost in what the tasks print, and after, to be seen
                  tell!
                  #(tell-misplaced! printers (propagate/read-config root) chantier (into {} chosen))
                  _ (tell!)
                  results (doall (for [[n dir] chosen] [n (run-in printers n dir env task args)]))
                  by-result (update-vals (group-by second results) #(str/join ", " (map first %)))]
              (title "Chantier: bb" task)
              (when-let [ok (:ok by-result)] (normalln "Successful:" ok))
              (when-let [without (:without by-result)] (normalln "Without this task:" without))
              (when-let [failed (:failed by-result)] (errorln "Failed:" failed))
              (tell!)
              (if (or (:failed by-result) (not (:ok by-result))) 1 0)))))
