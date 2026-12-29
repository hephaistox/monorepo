(ns tasks.la
  "The deliveries of several projects at the same time, each by its own `bb la`: only their order, what stops and what
  each one becomes are here. Shared by `bb chantier la` and `bb propagate`.

  Several static sites may wait to be tried at the same time, and there is one keyboard: it is read here only, and each
  site is given its Enter when its turn comes, see [[try-site!]]."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.string   :as str])
  (:import (java.util.concurrent LinkedBlockingQueue TimeUnit)))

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

(defn keyboard
  "The lines typed in `reader`, read once and for all: `:closed` follows the last one."
  [reader]
  (let [typed (LinkedBlockingQueue.)]
    (doto (Thread. ^Runnable
                   (fn []
                     (binding [*in* reader]
                       (loop []
                         (if-let [line (read-line)]
                           (do (.put typed line) (recur))
                           (.put typed :closed))))))
      (.setDaemon true)
      (.start))
    typed))

(def ^:private the-keyboard "Read only once a site waits for it." (delay (keyboard *in*)))

(defn- forget!
  "Forgets what was `typed` before it was asked for."
  [typed]
  (loop [] (when (string? (.peek typed)) (.poll typed) (recur))))

(defn- typed!
  "The next line of `typed`, `nil` when the process `la` ends first. `:closed` stays for the next ones."
  [typed la]
  (loop []
    (let [line (.poll typed poll-ms TimeUnit/MILLISECONDS)]
      (cond
        (= :closed line) (do (.put typed :closed) :closed)
        line line
        (p/alive? la) (recur)))))

(defn to-try
  "What is asked of who tries a static site served on `address`."
  [address]
  (str "- served" (when address (str " on " address)) ": try it, then press Enter"))

(def ^:private one-trial "Held by the site being tried." (Object.))

(defn try-site!
  "Has the static site that `la` starts tried by hand, one site at a time: once the `log` tells it is served, `(tell!)` is
  called, and Enter is given to that site alone. Without a keyboard, its input is closed: it can't be tried, and fails."
  ([la log trial] (try-site! la log trial the-keyboard))
  ([la log {:keys [address tell!]} typed]
   (loop [] (when (and (p/alive? la) (not (served? log address))) (Thread/sleep poll-ms) (recur)))
   (locking one-trial
     (when (p/alive? la)
       (forget! (force typed))
       (tell!)
       (let [line (typed! (force typed) la)
             in (:in la)]
         (try (when (string? line) (.write in (.getBytes "\n")) (.flush in))
              (.close in)
              ;; ended meanwhile
              (catch java.io.IOException _ nil)))
       ;; the next one is told once this one is over
       (when (p/alive? la) @la)))))

(defn deliver!
  "[[start-la!]] then [[follow!]]; `trial`, `{:address :tell!}`, for a static site, tried on the way, see [[try-site!]]."
  [{:keys [dir env args log told trial]} pushed! stopped?]
  (let [la (start-la! dir env args log)]
    (if trial
      (doto (Thread. ^Runnable (fn [] (try-site! la log trial))) (.setDaemon true) (.start))
      (some-> (:in la)
              .close))
    (follow! la told pushed! stopped?)))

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
