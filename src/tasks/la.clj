(ns tasks.la
  "The deliveries of several projects at the same time, each by its own `bb la`: only their order, what stops and what
  each one becomes are here. Shared by `bb chantier la` and `bb propagate`."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]))

(defn start-la!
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
