(ns tasks.local
  "Points the hephaistox dependencies of a target project, and of its hephaistox dependencies, at their local
  sibling repos, when they need to be: a dependency whose repo has no change in progress (besides its pins) and whose
  current commit is pushed is pinned on that commit instead, unless `--all` asks for every one to be local.

  A dependency needs to be local when its repo has a change, when its current commit is on none of its remote
  branches (a pin on it would not build elsewhere), or when one of its own dependencies needs to be local: a project
  taking it by its sha would not see that change."
  (:require
   [auto-build.project.cfg-mgt :refer [extract-project git-subdir-data is-git-repo? project-dir]]
   [auto-build.project.deps    :as    pd
                               :refer [update-deps-edn]]
   [clojure.set]
   [tasks.common               :refer [local-root
                                       missing-dir-msg
                                       modified?
                                       monorepo-deps
                                       pushed?
                                       retrieve-local-git
                                       sub-project-dirs]]
   [tasks.latest               :as tl]
   [tasks.projects             :refer [print-repos]]))

(def all-options "Command line options asking for every dependency to be local." #{"--all" "-a"})

(def ^:private needs (atom {}))

(defn why-local
  "Why the project in `dir` has to be taken locally: `:modified`, `:not-pushed`, `:local-dep` (one of its own
  dependencies has to), or `nil` when it can be pinned on its current commit. `nil` without `dir`."
  [printers dir]
  (when dir
    (if (contains? @needs dir)
      (get @needs dir)
      (let [why (cond
                  (modified? dir) :modified
                  (not (pushed? dir)) :not-pushed
                  (some #(why-local printers %)
                        (concat (keep :dir (monorepo-deps dir printers))
                                (sub-project-dirs dir printers)))
                  :local-dep)]
        (swap! needs assoc dir why)
        why))))

(def ^:private reasons
  {:modified "its repo has a change in progress"
   :not-pushed "its commit is not pushed"
   :local-dep "one of its dependencies is local"
   :all "--all"})

(defn- pin-on-head
  "Pins the dependency `flat-dep` of `local-app-dir` on the current commit of `dir`, with `update-fn` writing `file`:
  its repo is clean and pushed."
  [printers update-fn local-app-dir flat-dep dir file]
  (tl/pin printers update-fn false local-app-dir flat-dep (tl/local-sha dir) file))

(defn local-dep
  "`dep` pointing at `local-root`: no more `:git/sha` nor `:git/url`, its `:hephaistox/root` (a sub project) appended."
  [dep local-root]
  (let [{:hephaistox/keys [root]} dep]
    (-> dep
        (assoc :local/root (str local-root (when root (str "/" root))))
        (dissoc :git/sha :git/url))))

(defn- bb-deps-to-local
  "Points the hephaistox tooling dependencies (e.g. `auto-build`) of the `bb.edn` of `local-app-dir` at their
  sibling repo, as `bb.edn` is not part of the `deps.edn` dependency graph."
  [{:keys [normalln errorln]
    :as printers}
   all?
   local-app-dir]
  (doseq [{:keys [dep-alias dep path is-local?]
           :as bb-dep}
          (pd/bb-hephaistox-deps printers local-app-dir)]
    (let [build-dir (-> dep-alias
                        str
                        extract-project
                        project-dir)
          why (when (is-git-repo? build-dir) (if all? :all (why-local printers build-dir)))]
      (cond
        (and (is-git-repo? build-dir) (nil? why)) (pin-on-head printers
                                                               (partial pd/update-bb-edn printers)
                                                               local-app-dir
                                                               bb-dep
                                                               build-dir
                                                               "bb.edn")
        is-local? (normalln (format "`%s` (bb.edn) is already targeting local version (%s)"
                                    dep-alias
                                    (get reasons why "kept")))
        (not (is-git-repo? build-dir))
        (errorln (format "`%s` (bb.edn) has no sibling repo `%s`, left as is" dep-alias build-dir))
        :else (let [root (local-root local-app-dir build-dir)]
                (normalln (format "`%s` (bb.edn) is moved to local root `%s` (%s)"
                                  dep-alias
                                  root
                                  (get reasons why "kept")))
                (pd/update-bb-edn printers
                                  local-app-dir
                                  path
                                  (-> dep
                                      (assoc :local/root root)
                                      (dissoc :git/sha :git/url))))))))

(defn move-to-local
  "Points the hephaistox dependencies of `target-dir`, and transitively of its hephaistox dependencies, at their
  directory, their `:hephaistox/dir`. A dependency without one is told and left as is."
  [{:keys [normalln errorln uri-str subtitle]
    :as printers}
   all?
   target-dir]
  (reset! needs {})
  (tl/clear-cache!)
  (normalln
   "Target project:"
   (uri-str target-dir)
   (if all? "- every dependency local" "- local when needed, else pinned on its current commit"))
  (loop [[local-app-dir & rlocal-app-dirs] #{target-dir}
         local-app-dir-done #{}]
    (when local-app-dir
      (let [local-app-git (retrieve-local-git local-app-dir git-subdir-data)
            deps (monorepo-deps local-app-dir printers)]
        (subtitle (format "Scan app in directory `%s`, branch `%s`"
                          local-app-dir
                          (:actual-branch local-app-git)))
        (doseq [{:keys [dep-alias dep path dir is-local?]
                 :as flat-dep}
                deps]
          (cond
            (and dir (not all?) (nil? (why-local printers dir))) (pin-on-head
                                                                  printers
                                                                  (partial update-deps-edn printers)
                                                                  local-app-dir
                                                                  flat-dep
                                                                  dir
                                                                  "deps.edn")
            is-local? (normalln (format
                                 "`%s` is already targeting local version (%s)"
                                 dep-alias
                                 (get reasons (if all? :all (why-local printers dir)) "kept")))
            (nil? dir) (errorln
                        (format "`%s` has no directory, left as is - %s" dep-alias missing-dir-msg))
            :else (let [{:keys [hephaistox/root]} dep
                        ;; `:dir` includes the sub project root, the local root adds it back
                        repo-dir (if root (subs dir 0 (- (count dir) (inc (count root)))) dir)
                        root-path (local-root local-app-dir repo-dir)]
                    (normalln (format "`%s` is moved to local root `%s` (%s)"
                                      dep-alias
                                      root-path
                                      (get reasons (if all? :all (why-local printers dir)) "kept")))
                    (update-deps-edn printers local-app-dir path (local-dep dep root-path)))))
        (bb-deps-to-local printers all? local-app-dir)
        (recur (clojure.set/difference (into #{}
                                             (concat rlocal-app-dirs
                                                     (keep :dir deps)
                                                     (sub-project-dirs local-app-dir printers)))
                                       (conj local-app-dir-done local-app-dir))
               (conj local-app-dir-done local-app-dir))))))

(defn run
  "Points the references of the target project, the first argument, at their local sibling repos when they need to
  be, every one with `--all` (or `-a`)."
  [{:keys [errorln uri-str]
    :as printers}
   cli-args]
  (let [all? (boolean (some all-options cli-args))
        target (->> cli-args
                    (remove all-options)
                    first
                    str)
        target-dir (project-dir target)]
    (if-not (is-git-repo? target-dir)
      (do (errorln "The target project" (uri-str target-dir) "is not a valid monorepo git repo")
          (print-repos printers))
      (move-to-local printers all? target-dir))))
