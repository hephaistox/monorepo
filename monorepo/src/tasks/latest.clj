(ns tasks.latest
  "Pins the hephaistox dependencies of a target project, and of its hephaistox dependencies, on a commit: the
  current commit of their local sibling by default, the latest commit of their `main` branch on their remote with
  `--remote`."
  (:require [auto-build.os.cmd :as build-cmd]
            [auto-build.project.cfg-mgt :refer
             [project-dir extract-project is-git-repo? git-subdir-data]]
            [auto-build.project.deps :as pd :refer [update-deps-edn]]
            [auto-build.tasks.maintenance :refer [parse-ls-remote]]
            [clojure.set]
            [tasks.common :refer [missing-dir-msg monorepo-deps pushed? sub-project-dirs]]
            [tasks.projects :refer [print-repos]]))

(def remote-options
  "Command line options asking for the latest commit of `main` on the remote."
  #{"--remote" "-r"})

(def ^:private cache
  "Cache of the git data of local repos, and of the remote `main` shas, used to limit git usage."
  (atom {}))

(defn- cached
  [k f]
  (if (contains? @cache k)
    (get @cache k)
    (let [v (f)] (swap! cache assoc k v) v)))

(defn local-sha
  "The current commit of the local repo in `dir`, `nil` if `dir` is unknown or not a repo."
  [dir]
  (when dir (:actual-sha (cached [:local dir] #(git-subdir-data dir)))))

(defn remote-main-sha
  "The latest commit of the `main` branch of the repo at `url`, `nil` if it can't be read."
  [url]
  (cached [:remote url]
          #(let [{:keys [status out-stream]}
                   (build-cmd/as-string ["git" "ls-remote" url "refs/heads/main"]
                                        ".")]
             (when (= :success status) (parse-ls-remote out-stream)))))

(defn dep-url
  "The url of the repo of the dependency `dep-alias`: the one it declares, otherwise the github repo named after it."
  [dep-alias dep]
  (or (:hephaistox/url dep)
      (:git/url dep)
      (str "https://github.com/hephaistox/" (extract-project dep-alias) ".git")))

(defn target-sha
  "The sha to pin the dependency `dep-alias` on: the latest commit of `main` on its remote when `remote?`, the
  current commit of its local sibling in `dir` otherwise."
  [remote? dep-alias dep dir]
  (if remote? (remote-main-sha (dep-url dep-alias dep)) (local-sha dir)))

(defn warn-not-pushed
  "Tells when the local commit `sha` a dependency `dep-alias` is pinned on, the current commit of `dir`, is on none of
  its remote branches: the pin builds here only, until it is pushed."
  [{:keys [errorln]} remote? dep-alias dir sha file]
  (when (and (not remote?) dir sha (not (pushed? dir)))
    (errorln (format
               "`%s` (%s) is pinned on `%s`, a commit not pushed: it builds here only, push it (or `git fetch` if it is)"
               dep-alias
               file
               sha))))

(defn pinned-dep
  "`dep` pinned on `sha`: no more `:local/root`, the declared url and root kept as `:git/url` and `:deps/root`."
  [dep sha]
  (let [{:hephaistox/keys [url root]} dep]
    (cond-> (-> dep
                (dissoc :local/root)
                (assoc :git/sha sha))
      url (assoc :git/url url)
      root (assoc :deps/root root))))

(defn clear-cache!
  "Forgets the shas read so far: a repo given a commit since is read again."
  []
  (reset! cache {}))

(defn pin
  "Pins the dependency `dep-alias` of `local-app-dir` on `sha` with `update-fn` (writing `deps.edn` or `bb.edn`),
  telling what is done. Without `sha`, tells it can't be found and leaves the dependency as is."
  [{:keys [normalln errorln uri-str]} update-fn remote? local-app-dir
   {:keys [dep-alias dep path]} sha file]
  (cond (nil? sha) (errorln (format "No %s commit found for `%s` (%s), left as is"
                                    (if remote? "remote `main`" "local")
                                    dep-alias
                                    file)
                            (if remote?
                              ""
                              (str "- " missing-dir-msg)))
        (and (= sha (:git/sha dep)) (not (:local/root dep)))
          (normalln (format "`%s` (%s) is already on sha %s"
                            dep-alias
                            file
                            (uri-str sha)))
        :else (do (normalln (format "`%s` (%s) is moved from %s to sha %s"
                                    dep-alias
                                    file
                                    (if (:local/root dep)
                                      "its local version"
                                      (uri-str (:git/sha dep)))
                                    (uri-str sha)))
                  (update-fn local-app-dir path (pinned-dep dep sha)))))

(defn bb-deps-to-latest
  "Pins the hephaistox tooling dependencies (e.g. `auto-build`) of the `bb.edn` of `local-app-dir`, which is not part
  of the `deps.edn` dependency graph."
  [printers remote? local-app-dir]
  (doseq [{:keys [dep-alias dep], :as bb-dep}
            (pd/bb-hephaistox-deps printers local-app-dir)]
    (let [dir (-> dep-alias
                  extract-project
                  project-dir)
          sha (target-sha remote? dep-alias dep dir)]
      (pin printers
           (partial pd/update-bb-edn printers)
           remote?
           local-app-dir
           bb-dep
           sha
           "bb.edn")
      (warn-not-pushed printers remote? dep-alias dir sha "bb.edn"))))

(defn move-to-latest
  "Pins the hephaistox dependencies of `target-dir` and, transitively, of its hephaistox dependencies found locally."
  [{:keys [normalln uri-str subtitle], :as printers} remote? target-dir]
  (normalln "Target project:"
            (uri-str target-dir)
            (if remote? "- pinned on the latest commit of `main` on remotes" ""))
  (loop [[local-app-dir & rlocal-app-dirs] #{target-dir}
         local-app-dir-done #{}]
    (when local-app-dir
      (let [deps (monorepo-deps local-app-dir printers)]
        (subtitle (format "Scan app in directory `%s`, branch `%s`"
                          local-app-dir
                          (:actual-branch (cached [:local local-app-dir]
                                                  #(git-subdir-data
                                                     local-app-dir)))))
        (doseq [{:keys [dep-alias dep dir], :as flat-dep} deps]
          (let [sha (target-sha remote? dep-alias dep dir)]
            (pin printers
                 (partial update-deps-edn printers)
                 remote?
                 local-app-dir
                 flat-dep
                 sha
                 "deps.edn")
            (warn-not-pushed printers remote? dep-alias dir sha "deps.edn")))
        (bb-deps-to-latest printers remote? local-app-dir)
        (recur (clojure.set/difference (into #{}
                                             (concat rlocal-app-dirs
                                                     (keep :dir deps)
                                                     (sub-project-dirs local-app-dir printers)))
                                       (conj local-app-dir-done local-app-dir))
               (conj local-app-dir-done local-app-dir))))))

(defn run
  "Pins the references of the target project, the first argument, on their latest commit: the local one, or the
  remote `main` one with `--remote` (or `-r`)."
  [{:keys [errorln uri-str], :as printers} cli-args]
  (let [remote? (boolean (some remote-options cli-args))
        target (->> cli-args
                    (remove remote-options)
                    first
                    str)
        target-dir (project-dir target)]
    (if-not (is-git-repo? target-dir)
      (do (errorln "The target project"
                   (uri-str target-dir)
                   "is not a valid monorepo git repo")
          (print-repos printers))
      (move-to-latest printers remote? target-dir))))
