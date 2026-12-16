(ns tasks.local
  "Points the hephaistox dependencies of a target project, and of its hephaistox dependencies, at their local
  sibling repos."
  (:require [auto-build.project.cfg-mgt :refer
             [project-dir extract-project is-git-repo? git-subdir-data]]
            [auto-build.project.deps :as pd :refer [update-deps-edn]]
            [clojure.set]
            [tasks.common :refer
             [local-root missing-dir-msg monorepo-deps retrieve-local-git sub-project-dirs]]
            [tasks.projects :refer [print-repos]]))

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
  [{:keys [normalln errorln], :as printers} local-app-dir]
  (doseq [{:keys [dep-alias dep path is-local?]}
            (pd/bb-hephaistox-deps printers local-app-dir)]
    (let [build-dir (-> dep-alias
                        str
                        extract-project
                        project-dir)]
      (cond is-local? (normalln (format
                                  "`%s` (bb.edn) is already targeting local version"
                                  dep-alias))
            (not (is-git-repo? build-dir))
              (errorln (format "`%s` (bb.edn) has no sibling repo `%s`, left as is"
                               dep-alias
                               build-dir))
            :else (let [root (local-root local-app-dir build-dir)]
                    (normalln (format "`%s` (bb.edn) is moved to local root `%s`"
                                      dep-alias
                                      root))
                    (pd/update-bb-edn printers
                                      local-app-dir
                                      path
                                      (-> dep
                                          (assoc :local/root root)
                                          (dissoc :git/sha :git/url))))))))

(defn move-to-local
  "Points the hephaistox dependencies of `target-dir`, and transitively of its hephaistox dependencies, at their
  directory, their `:hephaistox/dir`. A dependency without one is told and left as is."
  [{:keys [normalln errorln uri-str subtitle], :as printers} target-dir]
  (normalln "Target project:" (uri-str target-dir))
  (loop [[local-app-dir & rlocal-app-dirs] #{target-dir}
         local-app-dir-done #{}]
    (when local-app-dir
      (let [local-app-git (retrieve-local-git local-app-dir git-subdir-data)
            deps (monorepo-deps local-app-dir printers)]
        (subtitle (format "Scan app in directory `%s`, branch `%s`"
                          local-app-dir
                          (:actual-branch local-app-git)))
        (doseq [{:keys [dep-alias dep path dir is-local?]} deps]
          (cond is-local? (normalln (format
                                      "`%s` is already targeting local version"
                                      dep-alias))
                (nil? dir) (errorln (format "`%s` has no directory, left as is - %s"
                                            dep-alias
                                            missing-dir-msg))
                :else (let [{:keys [hephaistox/root]} dep
                            ;; `:dir` includes the sub project root, the local root adds it back
                            repo-dir (if root
                                       (subs dir 0 (- (count dir) (inc (count root))))
                                       dir)
                            root-path (local-root local-app-dir repo-dir)]
                        (normalln (format "`%s` is moved to local root `%s`"
                                          dep-alias
                                          root-path))
                        (update-deps-edn printers
                                         local-app-dir
                                         path
                                         (local-dep dep root-path)))))
        (bb-deps-to-local printers local-app-dir)
        (recur (clojure.set/difference (into #{}
                                             (concat rlocal-app-dirs
                                                     (keep :dir deps)
                                                     (sub-project-dirs local-app-dir printers)))
                                       (conj local-app-dir-done local-app-dir))
               (conj local-app-dir-done local-app-dir))))))

(defn run
  "Points the references of the target project, the first argument, at their local sibling repos."
  [{:keys [errorln uri-str], :as printers} cli-args]
  (let [target (-> cli-args
                   first
                   str)
        target-dir (project-dir target)]
    (if-not (is-git-repo? target-dir)
      (do (errorln "The target project"
                   (uri-str target-dir)
                   "is not a valid monorepo git repo")
          (print-repos printers))
      (move-to-local printers target-dir))))
