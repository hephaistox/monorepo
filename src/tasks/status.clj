(ns tasks.status
  "How the projects of a chantier are: `bb chantier status <name>`, or `bb status` in its directory. What is not committed, what they
  pin of each other that is not the commit of its clone there, and what they take from a directory, which can't be delivered."
  (:require
   [auto-build.tasks.maintenance :as maintenance]
   [auto-build.tasks.ship        :as ship]
   [clojure.string               :as str]
   [tasks.chantier-list          :as chantier-list]
   [tasks.common                 :refer [monorepo-deps]]
   [tasks.propagate              :as propagate]))

(defn- lines
  [dir & args]
  (remove str/blank? (str/split-lines (str (:out (apply ship/sh dir "git" args))))))

(defn- short-sha [sha] (subs (str sha) 0 (min 7 (count (str sha)))))

(defn problems
  "What is to be told of the project `repo` of `dirs`, `{repo dir}`, those of a chantier, sub projects included: `{:changes :pins
  :local}`, lines each."
  [printers dirs repo]
  (let [trees (update-vals dirs #(hash-map :dir %))
        dir (dirs repo)]
    {:changes (lines dir "status" "--short")
     :pins (for [{:keys [dep-alias sha]
                  r :repo}
                 (propagate/pins-of printers trees repo)
                 :let [head (first (lines (dirs r) "rev-parse" "HEAD"))]
                 :when (and sha (not= r repo) (not= sha head))]
             (format "%s pinned at %s, %s is at %s" dep-alias (short-sha sha) r (short-sha head)))
     :local (distinct (for [d (maintenance/project-dirs printers dir)
                            {:keys [is-local? dep-alias]} (monorepo-deps d printers)
                            :when is-local?]
                        (str dep-alias " taken from a directory")))}))

(defn run
  "Tells how each project of `dirs`, `{repo dir}`, is. Returns an exit code: what it tells is no failure."
  [{:keys [title subtitle normalln errorln]
    :as printers}
   root
   chantier
   dirs]
  (let [config (propagate/read-config root)]
    (title "Status of the chantier" chantier)
    (doseq [[repo dir] (sort dirs)
            :let [{:keys [changes pins local]} (problems printers dirs repo)]]
      (subtitle repo)
      (normalln (chantier-list/told (chantier-list/state dir
                                                         (propagate/target-branch config repo))))
      (run! normalln changes)
      (run! errorln (concat pins local)))
    0))
