(ns tasks.chantier
  "Runs a task in every project of the chantier, the projects developed together that `chantier.edn` declares, at the root
  of the monorepo (`auto-build.project.chantier`). auto-build, when it is one of them, is the local one: `bb` loads it
  before any task, so no task of a project can choose it."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [babashka.fs                 :as fs]
   [babashka.process            :as p]
   [clojure.edn                 :as edn]
   [clojure.string              :as str]
   [tasks.propagate             :as propagate]))

(def delivering
  "The tasks that publish: a project is delivered from its directory, one after the other, on commits, not on clones."
  #{"la" "prod" "deploy" "propagate"})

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

(defn ordered
  "The directories of the projects of `chantier`, each after those it depends on."
  [printers {:keys [projects]}]
  (let [trees (into {} (map (fn [dir] [(str (fs/file-name dir)) {:dir dir}])) (vals projects))
        graph
        (into {} (map (fn [repo] [repo (propagate/upstreams printers trees repo)])) (keys trees))]
    (map #(get-in trees [% :dir]) (apply concat (propagate/layers graph (keys trees))))))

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
      (not-every? names only) (do (errorln "Not in the chantier:"
                                           (str/join ", " (sort (map str (remove names only))))
                                           "- choose among" (str/join ", " (sort names)))
                                  2)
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
