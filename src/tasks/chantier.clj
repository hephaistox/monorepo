(ns tasks.chantier
  "Runs a task in every project of the chantier, the projects developed together that `chantier.edn` declares, at the root
  of the monorepo (`auto-build.project.chantier`). auto-build, when it is one of them, is the local one: `bb` loads it
  before any task, so no task of a project can choose it.

  `bb chantier la` ends the chantier: it runs `bb la --keep --pins` in each project, after those it depends on. All that
  happens in a project is done by that command: only the order, what stops and the report are here."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [babashka.fs                 :as fs]
   [babashka.process            :as p]
   [clojure.edn                 :as edn]
   [clojure.set                 :as set]
   [clojure.string              :as str]
   [tasks.propagate             :as propagate]))

(def delivering
  "The tasks that publish, refused: production is decided project by project, from its directory. `la` is apart, see
  [[deliver-chantier]]."
  #{"prod" "deploy" "propagate"})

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

(defn- has-task?
  [dir task]
  (let [f (fs/path dir "bb.edn")]
    (and (fs/exists? f) (contains? (:tasks (edn/read-string (slurp (str f)))) (symbol task)))))

(defn- run-in
  "Runs `task` in `dir`: `:ok`, `:failed`, or `:without` when the project has no such task."
  [{:keys [title]} dir env task args]
  (if-not (has-task? dir task)
    :without
    (do (title (str (fs/file-name dir) ": bb " task))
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
  [dir target site?]
  (cond
    site? {:out "static site: `bb la --keep --pins` in its directory, it is tried on the computer"}
    (not (has-task? dir "la")) {:out "no task `la`, its auto-build is too old"}
    :else (do (git-lines dir "fetch" "-q" "origin")
              {:dirty? (boolean (seq (git-lines dir "status" "--porcelain")))
               :work (git-lines dir "log" "--format=%h %s" (str "origin/" target "..HEAD"))})))

(defn blocked-by
  "For each project of `graph` depending, through others or not, on one of `stopped`: that one."
  [graph stopped]
  (into {} (for [s (sort stopped) r (propagate/downstream graph s) :when (not (stopped r))] [r s])))

(defn la!
  "Runs `bb la` with `args` in `dir`, its output in the file `log`; does it succeed?"
  [dir env args log]
  (fs/create-dirs (fs/parent log))
  (zero? (:exit (apply p/shell
                       {:continue true
                        :dir dir
                        :extra-env env
                        :out (fs/file log)
                        :err :out}
                       "bb"
                       "la"
                       args))))

(defn fetch-lib!
  "Downloads the commit just delivered of `lib`, whose clone is `dir`: several projects pinning it at the same time would
  hinder each other in the cache of clojure. One that fails only leaves it to them."
  [lib dir]
  (when-let [sha (first (git-lines dir "rev-parse" "origin/main"))]
    (p/shell {:continue true
              :dir (str (fs/create-temp-dir))
              :out :string
              :err :string}
             "clojure"
             "-Sdeps"
             (pr-str {:deps {lib {:git/url (str "https://github.com/hephaistox/" (name lib) ".git")
                                  :git/sha sha}}})
             "-P")))

(defn deliver-all!
  "The result of each project of `order`, a list of layers: `:delivered`, `:failed`, or `:skipped` after one it depends
  on in `graph`. Those of a layer are delivered at the same time by `(deliver! repo)`, then `(delivered! repos)` is
  called."
  [graph order deliver! delivered!]
  (reduce (fn [results layer]
            (let [stopped? #(some (comp #{:failed :skipped} results) (get graph %))
                  runs (mapv (fn [r] [r (if (stopped? r) (delay :skipped) (future (deliver! r)))])
                             layer)
                  results (into results (map (fn [[r result]] [r @result])) runs)]
              (delivered! (filter (comp #{:delivered} results) layer))
              results))
          {}
          order))

(defn deliver-chantier
  "`bb chantier la`: tells what each project of the `chantier` of `root` would deliver, and with `go?`, once the tests of
  all succeed on the local clones, delivers them, each after those it depends on. The chantier is closed when nothing is
  left. `only`, when not empty, restricts it to these projects. Returns an exit code."
  [{:keys [title subtitle normalln errorln uri-str]
    :as printers}
   root
   {:keys [projects socle]
    :as chantier}
   only
   go?]
  (let [config (propagate/read-config root)
        dirs (dirs-of chantier)
        socle (some-> socle
                      project-name)
        graph (delivery-graph (graph-of printers chantier) socle)
        chosen (if (seq only) only (set (keys graph)))
        states (->> chosen
                    (mapv (fn [r] [r
                                   (future (read-state (dirs r)
                                                       (propagate/target-branch config r)
                                                       (contains? (set (:sites config)) r)))]))
                    (into {} (map (fn [[r state]] [r @state]))))
        out (into {} (keep (fn [[r state]] (when-let [why (:out state)] [r why]))) states)
        out (merge out
                   (update-vals (select-keys (blocked-by graph (set (keys out))) chosen)
                                #(str "waits for " %)))
        ready (set/difference chosen (set (keys out)))
        order (->> (propagate/layers graph (keys graph))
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
      (seq dirty) (do (errorln "Changes not committed, nothing is delivered:" (str/join ", " dirty))
                      1)
      (not go?)
      (do (normalln "Nothing is delivered yet. Once agreed:" (uri-str "bb chantier la --go")) 0)
      (some #{:failed} (doall (map #(run-in printers (dirs %) env "test" []) (apply concat order))))
      (do (errorln "The tests fail on the local clones, nothing is delivered") 1)
      :else (let [log #(str (fs/path root "target" "chantier" (str % ".log")))
                  libs (into {} (map (fn [[lib dir]] [(project-name dir) lib])) projects)
                  _ (title "Delivery")
                  results (deliver-all!
                           graph
                           order
                           (fn [r]
                             ;; the socle keeps its pins: without a commit, it has nothing to deliver
                             (if (and (= r socle) (empty? (get-in states [r :work])))
                               :delivered
                               (do (normalln r "- being delivered, followed in" (uri-str (log r)))
                                   (let [ok? (if (= r socle)
                                               (la! (dirs r) {} ["--keep"] (log r))
                                               (la! (dirs r) env ["--keep" "--pins"] (log r)))]
                                     (if ok?
                                       (normalln r "- delivered")
                                       (errorln r "- failed, see" (uri-str (log r))))
                                     (if ok? :delivered :failed)))))
                           (fn [repos]
                             (doseq [r repos
                                     :when (and (= "main" (propagate/target-branch config r))
                                                (< 1 (count (propagate/downstream graph r))))]
                               (fetch-lib! (libs r) (dirs r)))))
                  by-result (update-vals (group-by val results) #(str/join ", " (sort (map key %))))
                  applications (filter #(= :delivered (results %)) (keys (:target-branches config)))
                  sites (filter (set (:sites config)) chosen)
                  done? (and (empty? only)
                             (every? #{:delivered} (vals results))
                             (every? (set sites) (keys out)))]
              (title "Chantier: what is delivered")
              (when-let [ok (:delivered by-result)] (normalln "Delivered:" ok))
              (when-let [failed (:failed by-result)] (errorln "Failed:" failed))
              (when-let [skipped (:skipped by-result)]
                (errorln "Not delivered, one they depend on failed:" skipped))
              (doseq [[r why] (sort out)] (normalln "Not delivered:" r "-" why))
              (when (seq applications)
                (normalln "To try on la, then `bb prod` in the directory of each:"
                          (str/join ", " (sort applications))))
              (if done?
                (do (fs/move (fs/path root build-chantier/filename)
                             (fs/path root closed-file)
                             {:replace-existing true})
                    (normalln "The chantier is closed, its file is now" (uri-str closed-file)))
                (normalln
                 "The chantier stays open; run again, the command goes on with what is left"))
              (if (every? #{:delivered} (vals results)) 0 1)))))

(defn run
  "Runs the task of `cli-args` in the projects of the chantier of the monorepo in `root`, every one even when another has
  failed. Returns an exit code."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root
   cli-args]
  (let [{:keys [only task args]} (parse-args cli-args)
        file (fs/path root build-chantier/filename)
        chantier (when (fs/exists? file) (build-chantier/read-file (str (fs/canonicalize file))))
        names (set (map (comp str fs/file-name) (vals (:projects chantier))))]
    (cond
      (nil? chantier) (do (errorln "No"
                                   (uri-str build-chantier/filename)
                                   "at the root of the monorepo - see the README to write it")
                          1)
      (nil? task) (do (errorln "Which task? `bb chantier [--only <project>] <task>`") 2)
      (delivering task)
      (do (errorln (uri-str task) "publishes: run it in the directory of the project") 2)
      (and (= "la" task) (not (#{[] ["--go"]} args)))
      (do (errorln
           "`bb chantier la` shows what would be delivered, `bb chantier la --go` delivers it")
          2)
      (not-every? names only) (do (errorln "Not in the chantier:"
                                           (str/join ", " (sort (map str (remove names only))))
                                           "- choose among" (str/join ", " (sort names)))
                                  2)
      (= "la" task) (deliver-chantier printers root chantier only (= ["--go"] args))
      :else (let [env (local-env chantier)
                  _ (when (seq env) (normalln "auto-build in local too"))
                  results (doall (for [dir (ordered printers chantier)
                                       :let [n (str (fs/file-name dir))]
                                       :when (or (empty? only) (only n))]
                                   [n (run-in printers dir env task args)]))
                  by-result (update-vals (group-by second results) #(str/join ", " (map first %)))]
              (title "Chantier: bb" task)
              (when-let [ok (:ok by-result)] (normalln "Successful:" ok))
              (when-let [without (:without by-result)] (normalln "Without this task:" without))
              (when-let [failed (:failed by-result)] (errorln "Failed:" failed))
              (if (or (:failed by-result) (not (:ok by-result))) 1 0)))))
