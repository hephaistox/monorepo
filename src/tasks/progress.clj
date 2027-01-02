(ns tasks.progress
  "Follows each project on its way to production, step by step: its commit, its push to GitHub, the checks its branch
  waits for, its branch, the other workflows, then the deployments of its trial environment and of production. All is read
  when asked, on GitHub and Clever Cloud, and only printed: some projects are private, this repo is not. Nothing is
  changed, not even the remote branches known by the clones of the chantiers, whose commits to deliver are counted."
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]
   [babashka.process      :as p]
   [cheshire.core         :as json]
   [clojure.string        :as str]
   [tasks.clones          :as clones]
   [tasks.propagate       :as propagate]))

(def socle "The project of the socle." "auto-socle")

(defn kind-of
  "What delivering `repo` means, from the `config` of `bb propagate`: `:application`, `:site`, `:branch` when it is used
  from its branch, without a version, or `:library`."
  [config repo]
  (cond
    (some #{repo} (:sites config)) :site
    (some #{repo} (:used-from-branch config)) :branch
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

(def columns ["" "commit" "here" "push" "checks" "branch" "others" "la" "prod" "version"])

(def legend
  "✓ done   ▶ running   ✗ failed   here: commits to deliver   others: actions nothing waits for")

(def prod-legend
  "What the column of production says, the same for every kind of project."
  "prod: ✓ all is delivered   N waiting: commits waiting for bb prod   main: never released")

(defn cells
  "The cells of the line of a project, a step each, see [[columns]]: short, for the line to hold in a terminal, [[notes]]
  tells the rest. The commit followed, `:sha`, is the last one pushed, `:local` ones being only in the chantiers; `:arrived?` on its
  `:target`, `:pushed` first at that time. `:la` and `:prod` are its deployments, `:ahead` what production waits for. The
  production of a library is its last `:version`, that of a project used from its branch is this branch."
  [{:keys
    [error kind sha local target pushed checks arrived? others la la-address prod version ahead]}]
  (if error
    ["can't be read"]
    [(short-sha sha)
     (if (pos? local) (str "+" local) "")
     (or (hour pushed) "-")
     (if pushed (mark checks) "-")
     (if arrived? target "-")
     (mark others)
     (case kind
       :application (mark la)
       ;; the trial environment of a site is this computer
       :site (if la-address "▶ local" "-")
       "")
     (cond
       prod (mark prod)
       ;; never released: what runs somewhere is not known here
       (and (= :library kind) (nil? version)) target
       (zero? ahead) "-"
       :else (str ahead " waiting"))
     (or version "")]))

(def ^:private failures
  "How GitHub ends a run or a job that failed."
  #{"failure" "timed_out" "startup_failure"})

(defn- run-url
  "The page of the last run, among `runs`, of a workflow the `step` names: one that failed or runs."
  [{:keys [names]} runs]
  (->> runs
       (filter #(some #{(:workflowName %)} names))
       (sort-by :createdAt)
       last
       :url))

(defn- deploy-url
  "The page of the last deployment to production that failed, among `runs`; `nil` when GitHub tells none."
  [runs]
  (run-url {:names ["Deploy"]} (filter (comp failures :conclusion) runs)))

(defn links
  "Where each of the [[cells]] leads, `nil` for nowhere, after the page of the project itself: the page of GitHub on the
  step, the run itself when it failed or runs, then the trial environment, `:la-address`, and production, `:address`, or its
  deployment when it failed. The one of a failed run is its logs, see [[failed-job]]. What
  waits for production leads to its commits, a version to its tag, what is used from its branch to this branch."
  [{:keys
    [name error kind sha target checks others arrived? prod version ahead runs address la-address]}]
  (let [repo (str "https://github.com/hephaistox/" name)
        commit (str repo "/commit/" sha)
        tag (when version (str repo "/releases/tag/" version))
        branch (str repo "/tree/" target)]
    (if error
      [repo]
      [repo
       commit
       nil
       (str repo "/commits/" (if arrived? target sha))
       (or (run-url checks runs) (str commit "/checks"))
       branch
       (or (run-url others runs) (str repo "/actions"))
       la-address
       (cond
         (= :branch kind) branch
         (= :library kind) (cond
                             (nil? version) branch
                             (zero? ahead) tag
                             :else (str repo "/compare/" version "..." target))
         (= :failed (:state prod)) (or (deploy-url runs) address)
         (or prod (zero? ahead)) address
         :else (str repo "/compare/main..." target))
       tag])))

(defn notes
  "What the line of a project does not say: the checks and actions that failed or run, and the work at the root. That of the
  chantiers is told apart, see [[chantier-lines]]."
  [{:keys [error checks others la prod pushed works]}]
  (let [named (fn [state text]
                (when-let [names (seq (mapcat :names
                                       (filter #(= state (:state %)) [checks others])))]
                  (str text " " (str/join ", " names))))]
    (if error
      [(first (str/split-lines error))]
      (remove nil?
              (into [(named :failed "failed:")
                     (when (= :failed (:state la)) "la is not deployed")
                     (when (= :failed (:state prod)) "production is not deployed")
                     (when pushed (named :running "running:"))]
                    (for [{:keys [chantier commits]} works
                          :when (and (nil? chantier) (pos? commits))]
                      (str "at the root: " commits " to deliver")))))))

(defn followed
  "The `work` of a clone, with where it is on its way to the branch of arrival: `:pushed?`, its last commit being in `runs-of`, what
  GitHub answered by commit, `:pushed` the time when known, `:checks` and `:arrived?` on the branch, whose last commit is
  `on-target`. `checks` are those the branch waits for."
  [{:keys [head]
    :as work}
   checks
   on-target
   runs-of]
  (let [runs (get runs-of head)]
    (assoc work
           :runs runs
           :pushed? (contains? runs-of head)
           :pushed (first (sort (map :createdAt runs)))
           :checks (step checks runs)
           :arrived? (= head on-target))))

(defn colored
  "`line` with its marks in color, for a terminal: what runs, with its time, on a yellow background, seen at a glance."
  [line]
  (reduce (fn [l [m code]]
            (str/replace l m #(str "\u001b[" code "m" (if (vector? %) (first %) %) "\u001b[0m")))
          line
          {#"✓" "32"
           #"▶( \d\d:\d\d)?" "1;30;43"
           #"✗" "1;31"}))

(defn- linked
  "`text` leading to `url` when clicked, in a terminal that knows these links (OSC 8); the others show the text alone."
  [text url]
  (if (or (nil? url) (= "" text)) text (str "\u001b]8;;" url "\u001b\\" text "\u001b]8;;\u001b\\")))

(defn table
  "The lines of `rows`, their cells aligned; `urls`, a list by row, says where each cell leads."
  [rows & [urls]]
  (let [size (apply max (map count rows))
        rows (map #(take size (concat % (repeat ""))) rows)
        widths (apply map (fn [& column] (apply max (map count column))) rows)]
    (for [[row row-urls] (map vector rows (concat urls (repeat nil)))]
      (str/trimr (str/join "  "
                           (map (fn [cell w url]
                                  ;; the spaces of the alignment stay out of the link
                                  (str (linked cell url)
                                       (str/join (repeat (- (max 1 w) (count cell)) " "))))
                                row
                                widths
                                (concat row-urls (repeat nil))))))))

(defn- work-text
  "What the `work` of a chantier in the project `repo` is at, `url` being its page: its branch, then the commits to deliver, or the
  step their delivery has reached, and the files not committed."
  [{:keys [repo url branch commits dirty head pushed? checks arrived? target runs]} links?]
  (let [to (fn [text address] (if links? (linked text address) text))
        commit (str url "/commit/" head)]
    (str (to repo url)
         " ("
         branch
         ")"
         (cond
           (zero? commits) nil
           arrived? (str " " (to (str "✓ " target) (str url "/tree/" target)))
           ;; the checks of a commit that is not on its way are not asked for
           (and pushed? (not= :missing (:state checks))) (str " "
                                                              (to (str (mark checks) " checks")
                                                                  (or (run-url checks runs)
                                                                      (str commit "/checks"))))
           :else (str " +" commits))
         (when (pos? dirty) (str (if (zero? commits) " " ", ") dirty " not committed")))))

(defn chantier-lines
  "Under the projects, a line for each of the `chantiers`, their names, aligned: its projects having work, from the `states`
  `[repo state]`, see [[work-text]], then how many have none. Without any work, it can be closed. They lead to GitHub when `links?`."
  [chantiers states links?]
  (when (seq chantiers)
    (let [width (apply max (map count chantiers))]
      (into ["" "Chantiers"]
            (for [chantier chantiers
                  :let [works (for [[repo {:keys [name target works]}] states
                                    work works
                                    :when (= chantier (:chantier work))]
                                (merge {:dirty 0
                                        :branch chantier}
                                       work
                                       {:repo repo
                                        :target target
                                        :url (str "https://github.com/hephaistox/" name)}))
                        busy? (fn [{:keys [commits dirty]}] (or (pos? commits) (pos? dirty)))
                        busy (filter busy? works)
                        idle (- (count works) (count busy))]]
              (str chantier
                   (str/join (repeat (- width (count chantier)) " "))
                   "  "
                   (if (empty? busy)
                     "nothing to deliver, it can be closed"
                     (str (str/join "; " (map #(work-text % links?) busy))
                          (when (pos? idle) (str "; " idle " without work"))))))))))

(def answer-ms
  "How long a command is waited for: a connection cut while the computer slept never answers, and the table would stay as it
  was, without a word, until Ctrl-C."
  30000)

(defn call
  "What the command `args`, run in `dir`, answers: `{:exit :out :err}`. Not over after `ms`, it is stopped, and the
  exception thrown is [[late?]]."
  [dir ms args]
  (let [running (p/process {:dir dir
                            :in :inherit
                            :out :string
                            :err :string
                            :shutdown p/destroy-tree
                            :cmd args})
        answer (deref running ms nil)]
    (when-not answer
      (p/destroy-tree running)
      (throw (ex-info (str (first args) " does not answer") {:late? true})))
    answer))

(defn late?
  "Does the exception `e`, or one that caused it, tell a command that did not answer in time?"
  [e]
  (boolean (some (comp :late? ex-data) (take-while some? (iterate ex-cause e)))))

(defn- sh
  [dir & args]
  (let [{:keys [exit out err]} (call dir answer-ms args)]
    (when-not (zero? exit) (throw (ex-info (str/trim (str err)) {:args args})))
    (str/trim out)))

(def ^:private known
  "What never changes once read: how far a commit is from another, and which Clever applications a project has, the
  logs of a run that failed."
  (atom {}))

(defn- once
  "`(read!)`, called once for the key `k`; again the next time when it gives `nil`, an answer that did not come."
  [k read!]
  (if (contains? @known k)
    (get @known k)
    (let [v (read!)]
      (when (some? v) (swap! known assoc k v))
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

(def ^:private commit-runs
  "The part of the question asking the workflows of a commit."
  (str "... on Commit{oid checkSuites(first:100){nodes{status conclusion branch{name} "
       "workflowRun{url event createdAt updatedAt workflow{name}}}}}"))

(defn question
  "The one GraphQL question on all the `projects`, `{:name :heads}`: their branches, tags and the workflows of the last
  commit of each branch and of each of the `:heads`, those of the works to deliver. GitHub counts it as one, whatever their number, and apart from the
  requests of the deliveries."
  [projects]
  (str
   "{"
   (str/join
    " "
    (map-indexed
     (fn [i {:keys [name heads]}]
       (str
        "p"
        i
        ":repository(owner:\"hephaistox\",name:"
        (json/generate-string name)
        "){"
        (str/join " "
                  (for [b ["main" "la"]]
                    (str b ":ref(qualifiedName:\"refs/heads/" b "\"){target{" commit-runs "}}")))
        (str/join (map-indexed
                   (fn [n head]
                     (str " h" n ":object(oid:" (json/generate-string head) "){" commit-runs "}"))
                   heads))
        " tags:refs(refPrefix:\"refs/tags/\",first:100,"
        "orderBy:{field:TAG_COMMIT_DATE,direction:DESC})"
        "{nodes{name target{oid ... on Commit{committedDate} ... on Tag{tagger{date} target{oid}}}}}}"))
     projects))
   "}"))

(defn- runs-in
  "The workflows of a `commit` of the answer, as [[step]] takes them; the checks of other tools are left out."
  [commit]
  (for [{:keys [status conclusion branch workflowRun]} (get-in commit [:checkSuites :nodes])
        :when workflowRun]
    (merge (select-keys workflowRun [:url :event :createdAt :updatedAt])
           {:workflowName (get-in workflowRun [:workflow :name])
            :status (some-> status
                            str/lower-case)
            :conclusion (some-> conclusion
                                str/lower-case)
            :headBranch (:name branch)})))

(defn answers
  "What `answer`, to the [[question]] on `projects`, says of each, in order: `{:branches {name sha} :tags {name sha}
  :tagged {name date} :runs {sha runs}}`, or its `:error`: a project GitHub does not find does not hide the others."
  [projects {:keys [data errors message]}]
  (map-indexed (fn [i {:keys [heads]}]
                 (let [k (str "p" i)
                       {:keys [main la tags]
                        :as found}
                       (get data (keyword k))
                       commits (remove nil?
                                       (into [(:target main) (:target la)]
                                             (map #(get found (keyword (str "h" %))))
                                             (range (count heads))))]
                   (if found
                     {:branches (into {}
                                      (for [[b {:keys [target]}] {"main" main
                                                                  "la" la}
                                            :when target]
                                        [b (:oid target)]))
                      :tags (into {}
                                  (for [{:keys [name target]} (:nodes tags)]
                                    ;; an annotated tag is on the commit it names
                                    [name (or (get-in target [:target :oid]) (:oid target))]))
                      :tagged
                      (into {}
                            (for [{:keys [name target]} (:nodes tags)]
                              [name (or (get-in target [:tagger :date]) (:committedDate target))]))
                      :runs (into {} (map (juxt :oid runs-in)) commits)}
                     {:error (or (some #(when (= k (first (:path %))) (:message %)) errors)
                                 (:message (first errors))
                                 message
                                 "GitHub does not answer")})))
               projects))

(defn- ask
  "The [[answers]] of GitHub on `projects`."
  [root projects]
  (let [{:keys [out err]}
        (call root answer-ms ["gh" "api" "graphql" "-f" (str "query=" (question projects))])]
    ;; it fails as soon as one project is not found, the others are answered all the same
    (answers projects
             (or (try (json/parse-string out true) (catch Exception _ nil))
                 {:message (not-empty (str/trim (str err)))}))))

(defn failed-job
  "The address of the logs of the first job that failed, among the `jobs` of a run."
  [jobs]
  (:html_url (first (filter (comp failures :conclusion) jobs))))

(defn- to-logs
  "The `run` of the project in `dir`, its `:url` leading to the logs of the job that failed when it failed. Asked once for
  each run, tried again included: in the question on all the projects it would cost forty times the quota."
  [dir
   {:keys [url conclusion updatedAt]
    :as run}]
  (if-let [id (when (failures conclusion) (second (re-find #"/runs/(\d+)" (str url))))]
    (assoc run
           :url
           (or (try (once [:logs url updatedAt]
                          #(-> (sh
                                dir
                                "gh"
                                "api"
                                (str "repos/{owner}/{repo}/actions/runs/" id "/jobs?per_page=100"))
                               (json/parse-string true)
                               :jobs
                               failed-job))
                    (catch Exception _ nil))
               url))
    run))

(defn- clever
  "What `clever` answers to `args`, `nil` when it can't: not installed, or not connected. It is then not told."
  [dir & args]
  (try (json/parse-string (apply sh dir "clever" (concat args ["--format" "json"])) true)
       (catch Exception _ nil)))

(defn- clever-apps
  "The Clever applications of the project in `dir`, `{:la :prod}` their ids and `:address` the one of the trial one: the trial one by its address, in its
  `bb.edn` or on GitHub, production by its name. No id is written in a repository."
  [dir]
  (let [address (once [:la-address dir]
                      #(or (re-find #"https://app-[0-9a-f-]+\.cleverapps\.io"
                                    (slurp (str (fs/path dir "bb.edn"))))
                           (try (sh dir "gh" "variable" "get" "LA_URL") (catch Exception _ nil))))
        la (some-> address
                   (str/replace #"/+$" "")
                   ship/clever-app)
        apps (once :clever-apps
                   #(not-empty (vec (mapcat :applications (clever dir "applications" "list")))))
        by-id (into {} (map (juxt :app_id :name)) apps)
        by-name (into {} (map (juxt :name :app_id)) apps)]
    {:address address
     :la la
     :prod (by-name (production-name (by-id la)))}))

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

(defn served?
  "Does a server answer at `address`?"
  [address]
  (let [uri (java.net.URI. address)]
    (try (with-open [socket (java.net.Socket.)]
           (.connect socket (java.net.InetSocketAddress. (.getHost uri) (.getPort uri)) 300)
           true)
         (catch java.io.IOException _ false))))

(defn read-project
  "The state of the project whose files are in `dir`, as [[cells]] takes it, or its `:error`, from what GitHub answered on it, see
  [[answers]]. `works` are its clones with their `:commits` to deliver, `head` the last one of them."
  [dir
   {:keys [kind target checks head name address local-address works]}
   {:keys [branches tags tagged error]
    runs-of :runs}]
  (try
    (when error (throw (ex-info error {})))
    (let [on-target (get branches target)
          main (get branches "main")
          local (reduce + (map :commits works))
          ;; the work being delivered, once pushed; until then, what was delivered last
          work-runs (when (and (pos? local) (not= head on-target)) (get runs-of head))
          sha (if (seq work-runs) head on-target)
          runs (map #(to-logs dir %) (or (seq work-runs) (get runs-of sha)))
          online? (= sha main)
          deploy (last (sort-by :createdAt
                                (filter #(and (= "Deploy" (:workflowName %))
                                              ;; `bb prod` runs the one of a site on `la`, that then moves `main`
                                              (or (= :site kind) (= "main" (:headBranch %))))
                                        runs)))
          apps (when (= :application kind) (clever-apps dir))
          activity #(when % (clever dir "activity" "--app" %))]
      (merge
       {:kind kind
        :name name
        :address address
        :la-address (:address apps)
        :runs runs
        :target target
        :sha sha
        ;; pushed, they are the work followed
        :local (if (or (seq work-runs) (= head on-target)) 0 local)
        :works
        (for [work works]
          (update (followed work checks on-target runs-of) :runs (partial mapv #(to-logs dir %))))
        :pushed (first (sort (map :createdAt runs)))
        :checks (step checks runs)
        :others (others checks runs)
        :arrived? (= sha on-target)}
       (case kind
         :library (let [version (last-version (keys tags))
                        ahead (if version (ahead-of dir (get tags version) on-target) 0)]
                    {:version version
                     :ahead ahead
                     :prod (when (and version (zero? ahead))
                             {:state :ok
                              :at (get tagged version)})})
         :branch {:ahead 0
                  :prod (when (= sha on-target)
                          {:state :ok
                           :at (:at (step checks runs))})}
         :application {:la (with-end (:la apps) sha (deployment (activity (:la apps)) sha))
                       :ahead (if online? 0 (ahead-of dir main on-target))
                       :prod (when online?
                               (let [checked (when (= "success" (:conclusion deploy))
                                               (:updatedAt deploy))]
                                 (cond-> (or (deployment (activity (:prod apps)) sha) {:state :ok})
                                   checked (assoc :over checked))))}
         :site {:ahead (if online? 0 (ahead-of dir main on-target))
                :la-address (when (and local-address (served? local-address)) local-address)
                :prod (when online?
                        {:at (:createdAt deploy)
                         :over (:updatedAt deploy)
                         :state (cond
                                  (nil? deploy) :ok
                                  (not= "completed" (:status deploy)) :running
                                  (= "success" (:conclusion deploy)) :ok
                                  :else :failed)})})))
    (catch Exception e
      ;; nothing is wrong with the project: the whole reading is done again
      (when (late? e) (throw e))
      {:name name
       :target target
       :works works
       :error (ex-message e)})))

(def refresh-ms
  "Between two readings: each asks GitHub one question, see [[question]], that answers 5000 an hour."
  10000)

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
  "What each of `repos` depends on, from what its files in `dirs`, `{repo dir}`, pin."
  [printers dirs repos]
  (let [trees (into {}
                    (keep (fn [r]
                            (when-let [dir (dirs r)]
                              [r {:dir dir}])))
                    repos)]
    (into {} (map (fn [r] [r (propagate/upstreams printers trees r)])) (keys trees))))

(defn- read-files!
  "Adds to `dirs`, an atom `{repo dir}`, the projects not read yet: a light clone in `tmp`, with the files telling their
  dependencies, as they are on their delivery branch. One that can't be is asked again the next time."
  [root config tmp dirs]
  (->>
    (distinct (concat (:projects config) [socle clones/monorepo]))
    (remove @dirs)
    (mapv
     (fn [repo]
       (future
        (let [dir (fs/path tmp repo)]
          (fs/delete-tree dir)
          (when
            (apply clones/clone! root repo (propagate/target-branch config repo) dir clones/light)
            (propagate/write-deps-files! (str dir) (str dir) "HEAD")
            (swap! dirs assoc repo (str dir)))))))
    (run! deref)))

(defn works-of
  "The clones of `repo` where work is done, among `works`, with their commits not on its `target` yet, `:commits`, the last one, `:head`,
  the `:branch` they are on, and how many files are not committed, `:dirty`. Nothing is asked to GitHub."
  [works repo target]
  (vec (for [{:keys [dir]
              :as work}
             works
             :when (= repo (:repo work))]
         (assoc work
                :head (sh dir "git" "rev-parse" "HEAD")
                :branch (str/trim (sh dir "git" "rev-parse" "--abbrev-ref" "HEAD"))
                :dirty (count (remove str/blank?
                                      (str/split-lines (sh dir "git" "status" "--porcelain"))))
                :commits (parse-long
                          (sh dir "git" "rev-list" "--count" (str "origin/" target "..HEAD")))))))

(defn- read-all
  [printers root tmp dirs]
  (let [config (propagate/read-config root)
        _ (read-files! root config tmp dirs)
        works (clones/works root)
        repos (vec (remove #{clones/monorepo} (distinct (concat (:projects config) [socle]))))
        projects (->> (ordered (dependencies printers @dirs repos) repos)
                      ;; the last one a delivery goes through
                      (#(concat % [clones/monorepo]))
                      (mapv (fn [repo]
                              (let [target (propagate/target-branch config repo)
                                    works (works-of works repo target)]
                                {:repo repo
                                 :dir (@dirs repo)
                                 :name (clones/repository-name repo)
                                 :works works
                                 :head (:head (first (filter (comp pos? :commits) works)))
                                 :heads (distinct (map :head (filter (comp pos? :commits) works)))
                                 :kind (kind-of config repo)
                                 :target target
                                 :address (get-in config [:addresses repo])
                                 :local-address (get-in config [:local-addresses repo])
                                 :checks (get-in config [:checks repo] [ship/validation])}))))]
    (->> (ask root projects)
         (pmap (fn [{:keys [repo dir name target works]
                     :as project}
                    answer]
                 [repo
                  (if dir
                    (read-project dir project answer)
                    {:name name
                     :target target
                     :works works
                     :error (or (:error answer) "not read on GitHub")})])
               projects)
         doall)))

(defn- time-of-day [at] (.format at (java.time.format.DateTimeFormatter/ofPattern "HH:mm:ss")))

(defn stale
  "What tells that the table is not up to date: `reason`, and the time `since` when it was last read, `nil` when never."
  [reason since]
  (str reason
       (when since (str " since " (time-of-day since) ", the table is the one read then"))
       ", asked again every "
       (quot refresh-ms 1000)
       " s"))

(defn- show!
  "Prints the `states` of the projects read `at` this time, then the `chantiers` open; `live?` in a terminal, `reason` why they are not up to date."
  [{:keys [title errorln]} live? {:keys [at states chantiers]} reason]
  (let [rows (cons columns (map (fn [[repo state]] (into [repo] (cells state))) states))
        urls (when live? (cons nil (map (comp links second) states)))]
    ;; the screen is cleared once all is read: the former table stays meanwhile
    (when live? (print "\u001b[2J\u001b[H"))
    (title "Where the projects are, at" (time-of-day at))
    (run! println (map (if live? colored identity) (table rows urls)))
    (println (str "\n" (str/join "\n" (map (if live? colored identity) [legend prod-legend]))))
    (doseq [[repo state] states
            :let [told (notes state)]
            :when (seq told)]
      (println (str repo " - " (str/join "; " told))))
    (run! println (map (if live? colored identity) (chantier-lines chantiers states live?)))
    (when live? (println (str "\nUpdated every " (quot refresh-ms 1000) " s, Ctrl-C to stop")))
    (when reason (errorln (stale reason at)))))

(defn run
  "Tells where each project of the monorepo in `root` is, itself included, in the order they are delivered, then where the work of each chantier open is: in a terminal, the same table is updated until
  Ctrl-C; else, or with `--once`, it is printed once. When GitHub does not answer, the last table stays, with the time since
  when, and it is asked again. Returns an exit code, a failure when a project can't be read."
  [{:keys [errorln normalln]
    :as printers}
   root
   &
   args]
  (let [live? (and (not (some #{"--once"} args)) (terminal?))
        tmp (str (fs/canonicalize (fs/create-temp-dir {:prefix "progress"})))
        dirs (atom {})]
    ;; Ctrl-C ends it
    (.addShutdownHook (Runtime/getRuntime)
                      (Thread. ^Runnable (fn [] (fs/delete-tree tmp {:force true}))))
    (when live? (normalln "Reading GitHub…"))
    (loop [former nil]
      (let [{:keys [states reason]
             :as reading}
            (try {:at (java.time.LocalTime/now)
                  :chantiers (clones/chantiers root)
                  :states (read-all printers root tmp dirs)}
                 (catch Exception e
                   (if (late? e)
                     {:reason (ex-message (last (take-while some? (iterate ex-cause e))))}
                     (throw e))))
            shown (if reason former reading)]
        (cond
          shown (show! printers live? shown reason)
          live? (errorln (stale reason nil))
          :else (errorln reason))
        (flush)
        (cond
          live? (do (Thread/sleep refresh-ms) (recur shown))
          (or reason (some (comp :error second) states)) 1
          :else 0)))))
