(ns tasks.progress
  "Tells where each project is on its way to production: what is only on this computer, what its integration branch has,
  `la` for an application, and what production has. All is read on GitHub when asked, and only printed: some projects
  are private, this repo is not. Nothing is changed, not even the remote branches known by the clones."
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]
   [babashka.process      :as p]
   [cheshire.core         :as json]
   [clojure.string        :as str]
   [tasks.propagate       :as propagate]))

(def socle "The project of the socle, that no propagation updates." "auto-socle")

(defn kind-of
  "What delivering `repo` means, from the `config` of `bb propagate`: `:application`, `:site` or `:library`."
  [config repo]
  (cond
    (some #{repo} (:sites config)) :site
    (= "la" (propagate/target-branch config repo)) :application
    :else :library))

(defn last-version
  "The highest version among `tags`, release candidates and other tags left out; `nil` when there is none."
  [tags]
  (->> tags
       (keep #(when-let [[_ & numbers] (re-matches #"v?(\d+)\.(\d+)\.(\d+)" %)]
                [(mapv parse-long numbers) %]))
       sort
       last
       second))

(defn checks-text
  "What the `runs` of a commit say of its `checks`."
  [checks runs]
  (let [{:keys [failed pending missing]} (ship/checks-state checks runs)]
    (cond
      (seq failed) (str "FAILED: " (str/join ", " (map :workflowName failed)))
      (seq pending) (str "running: " (str/join ", " pending))
      (seq missing) (str "not checked: " (str/join ", " missing))
      :else "checked")))

(defn deploy-text
  "What the last `run` of the deployment says of production."
  [{:keys [status conclusion]}]
  (cond
    (nil? status) "never deployed"
    (not= "completed" status) "being deployed"
    (= "success" conclusion) "online"
    :else (str "last deployment FAILED (" conclusion ")")))

(defn- short-sha [sha] (subs sha 0 (min 7 (count sha))))

(defn- waiting [n] (if (zero? n) "up to date" (str n " waiting for bb prod")))

(defn cells
  "The cells of the line of a project: what is only here, what its integration branch has, and what production has.
  `:local` is the number of commits only here, `:branch` the one checked out, `:target` the integration one, its commit
  `:sha` and `:checks` text; then, `:main` the commit of production and `:deploy` its last deployment, or for a library
  `:version`, and `:ahead`, what production waits for."
  [{:keys [error kind local dirty? branch target sha checks main deploy version ahead]}]
  (if error
    [(str "can't be read: " (first (str/split-lines error))) "" ""]
    [(str (if (zero? local) "-" (str local " to deliver"))
          (when dirty? ", not committed")
          (when (not= branch target) (str ", on " branch)))
     (str target " " (short-sha sha) " " checks)
     (case kind
       :application (str (short-sha main) " " (deploy-text deploy) ", " (waiting ahead))
       :site (deploy-text deploy)
       (cond
         (nil? version) "no version yet"
         (zero? ahead) (str version ", up to date")
         :else (str version ", " ahead " since")))]))

(defn table
  "The lines of `rows`, their cells aligned."
  [rows]
  (let [widths (apply map (fn [& column] (apply max (map count column))) rows)]
    (for [row rows]
      (str/trimr
       (str/join "  " (map (fn [cell w] (format (str "%-" (max 1 w) "s") cell)) row widths))))))

(defn- sh
  [dir & args]
  (let [{:keys [exit out err]} (apply p/shell
                                      {:dir dir
                                       :continue true
                                       :out :string
                                       :err :string}
                                      args)]
    (when-not (zero? exit) (throw (ex-info (str/trim (str err)) {:args args})))
    (str/trim out)))

(defn- api
  [dir path]
  (json/parse-string (sh dir "gh" "api" (str "repos/{owner}/{repo}/" path)) true))

(defn- ahead-of
  "How many commits `to` has that `from` has not, on GitHub."
  [dir from to]
  (:ahead_by (api dir (str "compare/" from "..." to))))

(defn- head [dir branch] (:sha (api dir (str "commits/" branch))))

(defn read-project
  "The state of the project in `dir`, as [[cells]] takes it, or its `:error`."
  [dir {:keys [kind target checks]}]
  (try (let [sha (head dir target)]
         (merge {:kind kind
                 :target target
                 :sha sha
                 :local (parse-long
                         (sh dir "git" "rev-list" "--count" (str "origin/" target "..HEAD")))
                 :dirty? (not (str/blank? (sh dir "git" "status" "--porcelain")))
                 :branch (sh dir "git" "branch" "--show-current")
                 :checks (checks-text checks (ship/runs-of dir sha nil))}
                (if (= :library kind)
                  (let [version (last-version (map :name (api dir "tags?per_page=100")))]
                    {:version version
                     :ahead (if version (ahead-of dir version target) 0)})
                  {:main (head dir "main")
                   :ahead (ahead-of dir "main" target)
                   :deploy (first (json/parse-string (sh dir
                                                         "gh"
                                                         "run" "list"
                                                         "--workflow" "Deploy"
                                                         "--limit" "1"
                                                         "--json" "status,conclusion")
                                                     true))})))
       (catch Exception e {:error (ex-message e)})))

(def refresh-ms
  "Between two readings: each asks GitHub some 60 times, that answers 5000 times an hour."
  120000)

(defn- terminal?
  "Is the output shown in a terminal, not read by a program?"
  []
  (zero? (:exit (p/shell {:continue true} "test" "-t" "1"))))

(defn- read-all
  [root]
  (let [config (propagate/read-config root)]
    (->> (conj (vec (:projects config)) socle)
         (filter #(fs/exists? (fs/path root % ".git")))
         sort
         (map (fn [repo] [repo (str (fs/path root repo))]))
         (cons ["monorepo" root])
         (pmap (fn [[repo dir]] [repo
                                 (read-project
                                  dir
                                  {:kind (kind-of config repo)
                                   :target (propagate/target-branch config repo)
                                   :checks (get-in config [:checks repo] [ship/validation])})]))
         doall)))

(defn run
  "Tells where each project of the monorepo in `root` is, itself included: in a terminal, the same table is updated until
  Ctrl-C; else, or with `--once`, it is printed once. Returns an exit code, a failure when a project can't be read."
  [{:keys [title normalln]} root & args]
  (let [live? (and (not (some #{"--once"} args)) (terminal?))]
    (when live? (normalln "Reading GitHub…"))
    (loop []
      (let [states (read-all root)
            rows (cons ["" "here" "la or main" "production"]
                       (map (fn [[repo state]] (into [repo] (cells state))) states))]
        ;; the screen is cleared once all is read: the former table stays meanwhile
        (when live? (print "\u001b[2J\u001b[H"))
        (title "Where the projects are, at"
               (.format (java.time.LocalTime/now)
                        (java.time.format.DateTimeFormatter/ofPattern "HH:mm:ss")))
        (run! println (table rows))
        (when live? (println (str "\nUpdated every " (quot refresh-ms 1000) " s, Ctrl-C to stop")))
        (flush)
        (if live?
          (do (Thread/sleep refresh-ms) (recur))
          (if (some (comp :error second) states) 1 0))))))
