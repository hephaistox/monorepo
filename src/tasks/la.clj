(ns tasks.la
  "The deliveries of several projects at the same time, each by its own `bb la`: only their order, what stops and what
  each one becomes are here. Shared by `bb chantier la` and `bb propagate`.

  A static site is started on the computer by its `bb la`: it is stopped at once, and tried later, with the others, see
  `tasks.trials`."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.string   :as str]))

(defn start-la!
  "Starts `bb la` with `args` in `dir`, its output in the file `log`. Nothing it runs reads the keyboard: what it
  waits for is written in its `:in`."
  [dir env args log]
  (fs/create-dirs (fs/parent log))
  (apply p/process
         {:dir dir
          :extra-env env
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

(defn follow!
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

(defn deliver-all!
  "The result of each project of `order`: `:delivered`, `:failed`, or `:skipped` after one it depends on in `graph`. All
  are delivered at the same time, each as soon as those it depends on are pushed, or delivered for those of `published`;
  the ones of `lasts` once every other one is over. `(deliver! repo shas pushed! stopped?)` delivers one: `shas` are the
  commits of those it depends on, `{repo sha}`, it calls `(pushed! sha)` once its own is, and gives up when `(stopped?)`,
  one it depends on having failed."
  [graph
   order
   {:keys [published lasts]
    :or {published #{}
         lasts #{}}}
   deliver!]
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
