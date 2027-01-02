(ns tasks.la
  "The deliveries of several projects at the same time, each by its own `bb la`: only their order, what stops and what
  each one becomes are here. Shared by `bb chantier la` and `bb propagate`.

  A static site is started on the computer by its `bb la`: it is stopped at once, and tried later, with the others, see
  `tasks.trials`."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.edn      :as edn]
   [clojure.string   :as str]))

;; ********************************************************************************
;; *** What runs, and its end with the command
;; ********************************************************************************

(def ^:private life
  "The deliveries `:running`, and whether the command is `:over?`, interrupted: nothing starts any more."
  (atom {:over? false
         :running []}))

(def run-extension
  "Beside the log of a delivery, the file telling which process it is, for [[stop-left!]]."
  ".run")

(defn- identity-of
  "What tells the process `handle` from a later one of the same number, and who started it."
  [^java.lang.ProcessHandle handle]
  {:pid (.pid handle)
   :start (str (.orElse (.startInstant (.info handle)) nil))
   :parent (some-> ^java.lang.ProcessHandle (.orElse (.parent handle) nil)
                   .pid)})

(defn- stop-handle!
  "Stops the process `handle` and all those it started, by force those still there after some seconds."
  [^java.lang.ProcessHandle handle]
  (let [all (cons handle (iterator-seq (.iterator (.descendants handle))))]
    (run! #(.destroy ^java.lang.ProcessHandle %) all)
    (doseq [^java.lang.ProcessHandle h all]
      (try (.get (.onExit h) 5 java.util.concurrent.TimeUnit/SECONDS)
           (catch java.util.concurrent.TimeoutException _ (.destroyForcibly h))))))

(defn stop-left!
  "Stops the deliveries whose logs are in `dir`, left by a command killed before it could stop them: those of a command that
  still runs are not touched. Returns their logs."
  [dir]
  (vec (for [f (when (fs/exists? dir) (sort (fs/glob dir (str "*" run-extension))))
             :let [{:keys [pid]
                    :as known}
                   (edn/read-string (slurp (str f)))
                   handle (.orElse (java.lang.ProcessHandle/of pid) nil)
                   now (some-> handle
                               identity-of)]
             :when (and now (= (:start known) (:start now)) (not= (:parent known) (:parent now)))]
         (do (stop-handle! handle) (str/replace (str f) run-extension "")))))

(defn- stop-all!
  "Stops what runs; nothing starts after."
  []
  (->> (locking life (:running (swap! life assoc :over? true)))
       (filter p/alive?)
       (mapv #(future (stop-handle! (.toHandle ^Process (:proc %)))))
       (run! deref)))

(defn start-la!
  "Starts `bb la` with `args` in `dir`, its output in the file `log`. Nothing it runs reads the keyboard: what it
  waits for is written in its `:in`."
  [dir env args log]
  (fs/create-dirs (fs/parent log))
  (locking life
    (when (:over? @life) (throw (ex-info "The command is interrupted" {})))
    (let [la (apply p/process
                    {:dir dir
                     :extra-env env
                     :out (fs/file log)
                     :err :out}
                    "bb"
                    "la"
                    args)]
      (swap! life update :running #(conj (filterv p/alive? %) la))
      (spit (str log run-extension) (pr-str (identity-of (.toHandle ^Process (:proc la)))))
      la)))

(defn fetch-lib!
  "Downloads the commit `sha` just pushed of `lib`: several projects pinning it at the same time would hinder each other in
  the cache of clojure. One that fails only leaves it to them."
  [lib sha]
  (when-not (:over? @life)
    (p/shell {:continue true
              :dir (str (fs/create-temp-dir))
              :out :string
              :err :string}
             "clojure"
             "-Sdeps"
             (pr-str {:deps {lib {:git/url (str "https://github.com/hephaistox/" (name lib) ".git")
                                  :git/sha sha}}})
             "-P")))

(def poll-ms "How long between two looks at a delivery that runs." 500)

(defn follow!
  "Waits for the process `la`, that writes its commit in the file `told` once pushed: `(pushed! sha)` is then called. It is stopped once `(stopped?)`. Returns `:delivered`, `:failed`, or `:skipped` if stopped; throws when the command is
  interrupted: its end is not a failure."
  [la told pushed! stopped?]
  (loop [told? false]
    (let [alive? (p/alive? la)
          sha (when (and (not told?) (fs/exists? told)) (not-empty (slurp (str told))))]
      (when sha (pushed! sha))
      (cond
        (not alive?) (cond
                       (zero? (:exit @la)) :delivered
                       (:over? @life) (throw (ex-info "The command is interrupted" {}))
                       :else :failed)
        (stopped?) (do (p/destroy-tree la) @la :skipped)
        :else (do (Thread/sleep poll-ms) (recur (boolean (or told? sha))))))))

(def trial-start
  "What `bb la` says when it starts a static site on the computer."
  "On this computer: bb")

(defn- served?
  "Does the text of the `log` tell that the site is started, at its `address` when it is known?"
  [log address]
  (let [text (if (fs/exists? log) (slurp (str log)) "")
        start (str/index-of text trial-start)]
    (boolean (and start (or (nil? address) (str/index-of text address start))))))

(defn release-site!
  "Gives its Enter to the static site that `la` starts, as soon as the `log` tells it is served at `address`: it does start,
  and is tried once everything is delivered, see `tasks.trials`. Nobody waits for it."
  [la log address]
  (loop [] (when (and (p/alive? la) (not (served? log address))) (Thread/sleep poll-ms) (recur)))
  (try (doto (:in la) (.write (.getBytes "\n")) (.flush) (.close))
       ;; ended meanwhile
       (catch java.io.IOException _ nil)))

(defn last-said
  "The last line of the text of a `log` that tells something, without its colors."
  [log]
  (->> (str/split-lines (str/replace log #"\u001b\[[0-9;]*m" ""))
       (map #(str/replace % #"^[\s!>*]+" ""))
       (remove str/blank?)
       (remove #(str/starts-with? % "Its copy is kept in"))
       last))

(defn not-started
  "Why `bb la` could not start the static site, along the text of its `log`, `nil` when it did or failed before: `la` has the
  commit, so it is delivered."
  [log]
  (let [said (str (last-said log))] (when (str/starts-with? said "la has it, but") said)))

(defn deliver!
  "[[start-la!]] then [[follow!]]. A `site?` is started on the way, at its `address`, see [[release-site!]]; one that does not start
  is delivered all the same, see [[not-started]]."
  [{:keys [dir env args log told site? address]} pushed! stopped?]
  (let [la (start-la! dir env args log)]
    (if site?
      (doto (Thread. ^Runnable (fn [] (release-site! la log address))) (.setDaemon true) (.start))
      (some-> (:in la)
              .close))
    (let [result (follow! la told pushed! stopped?)]
      (if (and site? (= :failed result) (not-started (slurp (str log)))) :delivered result))))

(defn tell-interrupted!
  "Tells what an interrupted delivery leaves, from its `states`, see [[deliver-all!]]."
  [{:keys [title normalln]} states]
  (title "Interrupted: every delivery is stopped, and what is pushed stays")
  (doseq [[repo state] states]
    (normalln repo
              "-"
              ({:delivered "delivered"
                :pushed "pushed, its delivery is not finished"
                :stopped "started, nothing is pushed"
                :failed "failed"}
               state
               "not started")))
  (normalln "Run again, the command goes on with what is left"))

(defn- on-shutdown
  "The thread that, when the command is interrupted, stops all, then tells `on-interrupt` `[[repo state]]`: the `state` is
  `:delivered`, `:failed`, `:pushed`, `:stopped` before its push, or `nil`, not started."
  [order started pushed ends on-interrupt]
  (Thread. ^Runnable
           (fn []
             ;; before the stop: what it ends would seem to have failed
             (let [before (into {} (keep (fn [r] (when (realized? (ends r)) [r @(ends r)]))) order)]
               (stop-all!)
               ;; each tells the push it may have just done
               (doseq [r @started] (deref (ends r) (* 4 poll-ms) nil))
               (on-interrupt (vec (for [r order]
                                    [r
                                     (cond
                                       (#{:delivered :failed} (before r)) (before r)
                                       (deref (pushed r) 0 nil) :pushed
                                       (@started r) :stopped)])))
               ;; the program ends here, without writing what it kept
               (flush)))))

(defn deliver-all!
  "The result of each project of `order`: `:delivered`, `:failed`, or `:skipped` after one it depends on in `graph`. All
  are delivered at the same time, each as soon as those it depends on are pushed, or delivered for those of `published`;
  the ones of `lasts` once every other one is over. `(deliver! repo shas pushed! stopped?)` delivers one: `shas` are the
  commits of those it depends on, `{repo sha}`, it calls `(pushed! sha)` once its own is, and gives up when `(stopped?)`,
  one it depends on having failed. Interrupted, the command stops them all, and calls `on-interrupt`, see [[on-shutdown]]."
  [graph
   order
   {:keys [published lasts on-interrupt]
    :or {published #{}
         lasts #{}
         on-interrupt (constantly nil)}}
   deliver!]
  (let [pushed (into {} (map (juxt identity (fn [_] (promise)))) order)
        ends (into {} (map (juxt identity (fn [_] (promise)))) order)
        started (atom #{})
        hook (on-shutdown order started pushed ends on-interrupt)
        lost? #{:failed :skipped}
        one
        (fn [r]
          (let [ups (filter pushed (get graph r))
                stopped? (fn [] (some #(lost? (deref (ends %) 0 nil)) ups))]
            (when (contains? lasts r) (run! #(deref (ends %)) (remove (set lasts) order)))
            (let [shas
                  (into {} (map (fn [u] [u (if (published u) (do @(ends u) nil) @(pushed u))])) ups)
                  result (try (if (stopped?)
                                :skipped
                                (do (swap! started conj r)
                                    (deliver! r
                                              (into {} (filter val) shas)
                                              #(deliver (pushed r) %)
                                              stopped?)))
                              (catch Exception _ :failed))]
              ;; the end first: those waiting for the push then see a failure
              (deliver (ends r) result)
              (deliver (pushed r) nil))))]
    (.addShutdownHook (Runtime/getRuntime) hook)
    (run! deref (mapv #(future (one %)) order))
    (try (.removeShutdownHook (Runtime/getRuntime) hook)
         ;; interrupted: the command ends with the hook, and says nothing more
         (catch IllegalStateException _ @(promise)))
    (update-vals ends deref)))
