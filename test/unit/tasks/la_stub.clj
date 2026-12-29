(ns tasks.la-stub
  "What `bb la --pins-only` does of a project, as far as `bb propagate` sees it, for its tests: the true one is tested in
  auto-build, and needs GitHub. A project whose branch holds `refused.txt` is refused by GitHub."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.edn      :as edn]
   [clojure.string   :as str]
   [tasks.propagate  :as propagate]))

(defn- git
  [dir & args]
  (str/trim (:out (apply p/shell
                         {:dir (str dir)
                          :out :string
                          :err :string}
                         "git" "-c"
                         "user.name=t" "-c"
                         "user.email=t@example.invalid" args))))

(defn- options
  [args]
  (loop [[a & more] args
         res {:pins {}}]
    (case a
      nil res
      ("--pins-only" "--check") (recur more res)
      "--dry-run" (recur more (assoc res :dry-run? true))
      "--branch" (recur (rest more) (assoc res :branch (first more)))
      "--pushed" (recur (rest more) (assoc res :told (first more)))
      "--pin" (let [[dep-alias sha] (str/split (first more) #"=")]
                (recur (rest more) (assoc-in res [:pins dep-alias] sha))))))

(defn- pin!
  "Pins in the file `f` the dependencies at the commits `pins` gives, or at the last one published of the project beside."
  [root f pins]
  (let [text (slurp f)
        repos (map fs/file-name (filter fs/directory? (fs/list-dir root)))]
    (spit f
          (reduce (fn [text [dep-alias {:git/keys [sha]}]]
                    (if-let [repo (and sha (propagate/alias-repo repos dep-alias))]
                      (str/replace
                       text
                       sha
                       (or (pins (str dep-alias))
                           (first (str/split
                                   (git (fs/path root repo) "ls-remote" "origin" "refs/heads/main")
                                   #"\s"))))
                      text))
                  text
                  (:deps (edn/read-string text))))))

(defn -main
  [& args]
  (let [dir (fs/canonicalize ".")
        {:keys [branch pins dry-run? told]} (options args)
        config (fs/path (fs/parent dir) "resources" "propagate.edn")
        sites (when (fs/exists? config) (:sites (edn/read-string (slurp (str config)))))
        origin (git dir "remote" "get-url" "origin")
        w (str (fs/path (fs/create-temp-dir) "copy"))
        _ (git dir "clone" "-q" origin w)
        target (if (str/includes? (git w "branch" "-r") "origin/la") "la" "main")
        base (str "origin/" target)
        stop! (fn [msg] (println "! " msg) (System/exit 1))]
    (git w "switch" "-q" "-C" "work" base)
    (when branch
      (git w "fetch" "-q" (str dir) branch)
      (git w "reset" "-q" "--hard" "FETCH_HEAD")
      (try (git w "rebase" "-q" base)
           (catch Exception _ (stop! (str branch " does not rebase on " target)))))
    (when (fs/exists? (fs/path w "refused.txt")) (stop! "Commit validation fails"))
    (doseq [f (concat (fs/glob w "**deps.edn") (fs/glob w "**bb.edn"))]
      (pin! (fs/parent dir) (str f) pins))
    (when-not (str/blank? (git w "status" "--porcelain"))
      (git w "commit" "-q" "-a" "-m" (str "Pins " (str/join " " (keys pins)))))
    (let [sha (git w "rev-parse" "HEAD")]
      (cond
        (= sha (git w "rev-parse" base)) (println "Already up to date")
        dry-run? (println (git w "log" "--stat" (str base "..")))
        :else (git w
                   "push" "-q"
                   "origin" (str "HEAD:refs/heads/"
                                 (if (some #{(fs/file-name dir)} sites) "ship/pins" target))))
      (when-not (= sha (git w "rev-parse" base)) (spit told sha))
      ;; a static site is served until Enter
      (when (and (not dry-run?)
                 (some #{(fs/file-name dir)} sites)
                 (not= sha (git w "rev-parse" base)))
        (println "On this computer: bb local")
        (println "http://localhost:1")
        (when-not (read-line) (stop! "It could not be tried here"))))))
