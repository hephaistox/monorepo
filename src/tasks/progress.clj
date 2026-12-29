(ns tasks.progress
  "Follows each project on its way to production, step by step: the commit here, its push to GitHub, the checks its branch
  waits for, its branch, the other workflows, then the deployments of its trial environment and of production. All is read
  when asked, on GitHub and Clever Cloud, and only printed: some projects are private, this repo is not. Nothing is
  changed, not even the remote branches known by the clones."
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

(defn hour
  "The local time of `instant`, an ISO date or milliseconds, `nil` without one."
  [instant]
  (when instant
    (-> (if (number? instant)
            (java.time.Instant/ofEpochMilli instant)
            (java.time.Instant/parse instant))
        (.atZone (java.time.ZoneId/systemDefault))
        (.format (java.time.format.DateTimeFormatter/ofPattern "HH:mm")))))

(defn step
  "What the `runs` of a commit say of its workflows `names`: `{:state :names :at}`, `:state` being `:ok`, at the time the
  last one ended, `:failed`, `:running` or `:missing`, with their names. A commit is checked on its delivery branch, then
  again on the one it reaches: the first success counts."
  [names runs]
  (let [{:keys [failed pending missing]} (ship/checks-state names runs)
        first-ok (fn [n]
                   (->> runs
                        (filter #(and (= n (:workflowName %))
                                      (ship/ok-conclusions (:conclusion %))))
                        (map :updatedAt)
                        sort
                        first))
        ends (keep first-ok names)]
    (cond
      ;; checked again later, or on the branch it reached, the same commit is only confirmed
      (= (count ends) (count names)) {:state :ok
                                      :at (last (sort ends))}
      (seq failed) {:state :failed
                    :names (map :workflowName failed)}
      (seq pending) {:state :running
                     :names pending}
      :else {:state :missing
             :names missing})))

(defn others
  "The [[step]] of the workflows of `runs` that are not among `checks`, nor the deployment; `nil` when none ran."
  [checks runs]
  (when-let [names (->> runs
                        (remove #(= "skipped" (:conclusion %)))
                        (map :workflowName)
                        distinct
                        (remove (conj (set checks) "Deploy"))
                        seq)]
    (step names (remove #(= "skipped" (:conclusion %)) runs))))

(defn deployment
  "What the `activity` of a Clever application says of the commit `sha`: `{:state :at}`, `:at` when it started; `nil`
  when it never got there."
  [activity sha]
  (when-let [{:keys [state date]} (last (filter #(and (= "DEPLOY" (:action %)) (= sha (:commit %)))
                                                activity))]
    {:state (case state
              "OK" :ok
              ("FAIL" "CANCELLED") :failed
              :running)
     :at date}))

(defn production-name
  "The Clever application of production, by the name of the one of its trial environment: the same with `-la`."
  [la-name]
  (second (re-matches #"(.+)-la" (str la-name))))

(defn- short-sha [sha] (subs sha 0 (min 7 (count sha))))

(defn- mark
  "The cell of a step: done, and when it ended, or started when that is not known; running, and since when; failed."
  [{:keys [state at over]}]
  (str/trim (str (case state
                   nil "-"
                   :ok "✓"
                   :failed "✗"
                   "▶")
                 " "
                 (hour (or over at)))))

(def columns ["" "commit" "here" "pushed" "checks" "branch" "others" "la" "prod"])

(def legend
  "✓ done   ▶ running   ✗ failed   here: commits not pushed yet   others: actions nothing waits for")

(defn cells
  "The cells of the line of a project, a step each, see [[columns]]: short, for the line to hold in a terminal, [[notes]]
  tells the rest. The commit followed, `:sha`, is the last one pushed, `:local` ones being only here; `:arrived?` on its
  `:target`, `:pushed` first at that time. `:la` and `:prod` are its deployments, `:ahead` what production waits for; a
  library has a `:version` instead."
  [{:keys [error kind sha local target pushed checks arrived? others la prod version ahead]}]
  (if error
    ["can't be read"]
    [(short-sha sha)
     (if (pos? local) (str "+" local) "")
     (or (hour pushed) "-")
     (if pushed (mark checks) "-")
     (if arrived? target "-")
     (mark others)
     (if (= :application kind) (mark la) "")
     (cond
       (= :library kind) (cond
                           (nil? version) ""
                           (zero? ahead) version
                           :else (str version " +" ahead))
       prod (mark prod)
       (zero? ahead) "-"
       :else (str ahead " waiting"))]))

(defn notes
  "What the line of a project does not say: the checks and actions that failed or run, and how its clone is."
  [{:keys [error checks others la prod dirty? branch target pushed]}]
  (let [named (fn [state text]
                (when-let [names (seq (mapcat :names
                                       (filter #(= state (:state %)) [checks others])))]
                  (str text " " (str/join ", " names))))]
    (if error
      [(first (str/split-lines error))]
      (remove nil?
              [(named :failed "failed:")
               (when (= :failed (:state la)) "la is not deployed")
               (when (= :failed (:state prod)) "production is not deployed")
               (when pushed (named :running "running:"))
               (when dirty? "changes not committed")
               (when (not= branch target) (str "on the branch " branch))]))))

(defn colored
  "`line` with its marks in color, for a terminal: what runs, with its time, on a yellow background, seen at a glance."
  [line]
  (reduce (fn [l [m code]]
            (str/replace l m #(str "\u001b[" code "m" (if (vector? %) (first %) %) "\u001b[0m")))
          line
          {#"✓" "32"
           #"▶( \d\d:\d\d)?" "1;30;43"
           #"✗" "1;31"}))

(defn table
  "The lines of `rows`, their cells aligned."
  [rows]
  (let [size (apply max (map count rows))
        rows (map #(take size (concat % (repeat ""))) rows)
        widths (apply map (fn [& column] (apply max (map count column))) rows)]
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

(def ^:private known
  "What never changes once read: how far a commit is from another, and which Clever applications a project has."
  (atom {}))

(defn- once
  "`(read!)`, called once for the key `k`."
  [k read!]
  (if (contains? @known k)
    (get @known k)
    (let [v (read!)]
      (swap! known assoc k v)
      v)))

(defn- ahead-of
  "How many commits `to` has that `from` has not, on GitHub."
  [dir from to]
  (if (= from to)
    0
    (once [from to]
          #(:ahead_by (json/parse-string
                       (sh dir "gh" "api" (str "repos/{owner}/{repo}/compare/" from "..." to))
                       true)))))

(defn parse-refs
  "`{ref sha}` from what `git ls-remote` prints, an annotated tag on the commit it names."
  [text]
  (into (sorted-map)
        (for [l (str/split-lines text)
              :let [[sha ref] (str/split l #"\s+")]
              :when ref]
          [(str/replace ref #"\^\{\}$" "") sha])))

(defn- runs-of
  [dir sha]
  (json/parse-string (sh dir
                         "gh"
                         "run" "list"
                         "--commit" sha
                         "--limit" "100"
                         "--json"
                         "workflowName,status,conclusion,url,createdAt,updatedAt,event,headBranch")
                     true))

(defn- clever
  "What `clever` answers to `args`, `nil` when it can't: not installed, or not connected. It is then not told."
  [dir & args]
  (try (json/parse-string (apply sh dir "clever" (concat args ["--format" "json"])) true)
       (catch Exception _ nil)))

(defn- clever-apps
  "The ids of the Clever applications of the project in `dir`, `{:la :prod}`: the trial one by its address, in its
  `bb.edn` or on GitHub, production by its name. No id is written in a repository."
  [dir]
  (once [:apps dir]
        #(let [address (or (re-find #"https://app-[0-9a-f-]+\.cleverapps\.io"
                                    (slurp (str (fs/path dir "bb.edn"))))
                           (try (sh dir "gh" "variable" "get" "LA_URL") (catch Exception _ nil)))
               la (some-> address
                          (str/replace #"/+$" "")
                          ship/clever-app)
               apps (once :clever-apps
                          (fn [] (mapcat :applications (clever dir "applications" "list"))))
               by-id (into {} (map (juxt :app_id :name)) apps)
               by-name (into {} (map (juxt :name :app_id)) apps)]
           {:la la
            :prod (by-name (production-name (by-id la)))})))

(def ^:private seen-running
  "The deployments seen running, then the time they were seen over."
  (atom {}))

(defn- with-end
  "The `deployment` of `sha` to `app`, with the time it was seen `:over`: Clever does not tell it."
  [app
   sha
   {:keys [state]
    :as deployment}]
  (let [k [app sha]]
    (cond
      (= :running state) (do (swap! seen-running assoc k nil) deployment)
      (and state (contains? @seen-running k))
      (assoc deployment
             :over
             (get (swap! seen-running update k #(or % (System/currentTimeMillis))) k))
      :else deployment)))

(defn read-project
  "The state of the project in `dir`, as [[cells]] takes it, or its `:error`."
  [dir {:keys [kind target checks]}]
  (try
    (let [refs (parse-refs (sh dir "git" "ls-remote" "origin" "refs/heads/*" "refs/tags/*"))
          on-target (get refs (str "refs/heads/" target))
          main (get refs "refs/heads/main")
          local (parse-long (sh dir "git" "rev-list" "--count" (str "origin/" target "..HEAD")))
          head (sh dir "git" "rev-parse" "HEAD")
          ;; the work being delivered, once pushed; until then, what was delivered last
          work-runs (when (and (pos? local) (not= head on-target)) (runs-of dir head))
          sha (if (seq work-runs) head on-target)
          runs (or (seq work-runs) (runs-of dir sha))
          here (try (sh dir "git" "log" "-1" "--format=%cI" sha) (catch Exception _ nil))
          online? (= sha main)
          deploy (last (sort-by :createdAt
                                (filter #(and (= "Deploy" (:workflowName %))
                                              (= "main" (:headBranch %)))
                                        runs)))
          apps (when (= :application kind) (clever-apps dir))
          activity #(when % (clever dir "activity" "--app" %))]
      (merge
       {:kind kind
        :target target
        :sha sha
        ;; pushed, they are the work followed
        :local (if (or (seq work-runs) (= head on-target)) 0 local)
        :at (some-> here
                    java.time.OffsetDateTime/parse
                    .toInstant
                    str)
        :dirty? (not (str/blank? (sh dir "git" "status" "--porcelain")))
        :branch (sh dir "git" "branch" "--show-current")
        :pushed (first (sort (map :createdAt runs)))
        :checks (step checks runs)
        :others (others checks runs)
        :arrived? (= sha on-target)}
       (case kind
         :library
         (let [version (last-version (keep #(second (re-matches #"refs/tags/(.+)" %)) (keys refs)))]
           {:version version
            :ahead (if version (ahead-of dir (get refs (str "refs/tags/" version)) on-target) 0)})
         :application {:la (with-end (:la apps) sha (deployment (activity (:la apps)) sha))
                       :ahead (if online? 0 (ahead-of dir main on-target))
                       :prod (when online?
                               (let [checked (when (= "success" (:conclusion deploy))
                                               (:updatedAt deploy))]
                                 (cond-> (or (deployment (activity (:prod apps)) sha) {:state :ok})
                                   checked (assoc :over checked))))}
         :site {:ahead local
                :prod (when online?
                        {:at (:createdAt deploy)
                         :over (:updatedAt deploy)
                         :state (cond
                                  (nil? deploy) :ok
                                  (not= "completed" (:status deploy)) :running
                                  (= "success" (:conclusion deploy)) :ok
                                  :else :failed)})})))
    (catch Exception e {:error (ex-message e)})))

(def refresh-ms
  "Between two readings: each asks GitHub some 15 times, that answers 5000 times an hour."
  20000)

(defn- terminal?
  "Is the output shown in a terminal, not read by a program?"
  []
  (zero? (:exit (p/shell {:continue true} "test" "-t" "1"))))

(defn ordered
  "`repos` in the order a delivery goes through them: the [[socle]], then each after those of `graph` it depends on."
  [graph repos]
  (let [others (remove #{socle} repos)]
    (concat (filter #{socle} repos) (apply concat (propagate/layers graph others)))))

(defn- dependencies
  "What each of `repos` depends on, from what its clone in `root` pins."
  [printers root repos]
  (let [trees (into {}
                    (map (fn [r] [r {:dir (str (fs/path root r))}]))
                    repos)]
    (into {} (map (fn [r] [r (propagate/upstreams printers trees r)])) repos)))

(defn- read-all
  [root order]
  (let [config (propagate/read-config root)]
    (->> (conj (vec (:projects config)) socle)
         (filter #(fs/exists? (fs/path root % ".git")))
         order
         (mapv (fn [repo] [repo (str (fs/path root repo))]))
         ;; the last one a delivery goes through
         (#(conj % ["monorepo" root]))
         (pmap (fn [[repo dir]] [repo
                                 (read-project
                                  dir
                                  {:kind (kind-of config repo)
                                   :target (propagate/target-branch config repo)
                                   :checks (get-in config [:checks repo] [ship/validation])})]))
         doall)))

(defn run
  "Tells where each project of the monorepo in `root` is, itself included, in the order they are delivered: in a terminal, the same table is updated until
  Ctrl-C; else, or with `--once`, it is printed once. Returns an exit code, a failure when a project can't be read."
  [{:keys [title normalln]
    :as printers}
   root
   &
   args]
  (let [live? (and (not (some #{"--once"} args)) (terminal?))]
    (when live? (normalln "Reading GitHub…"))
    (loop []
      (let [states (read-all root #(ordered (dependencies printers root %) %))
            rows (cons columns (map (fn [[repo state]] (into [repo] (cells state))) states))]
        ;; the screen is cleared once all is read: the former table stays meanwhile
        (when live? (print "\u001b[2J\u001b[H"))
        (title "Where the projects are, at"
               (.format (java.time.LocalTime/now)
                        (java.time.format.DateTimeFormatter/ofPattern "HH:mm:ss")))
        (run! println (map (if live? colored identity) (table rows)))
        (println (str "\n" (if live? (colored legend) legend)))
        (doseq [[repo state] states
                :let [told (notes state)]
                :when (seq told)]
          (println (str repo " - " (str/join "; " told))))
        (when live? (println (str "\nUpdated every " (quot refresh-ms 1000) " s, Ctrl-C to stop")))
        (flush)
        (if live?
          (do (Thread/sleep refresh-ms) (recur))
          (if (some (comp :error second) states) 1 0))))))
