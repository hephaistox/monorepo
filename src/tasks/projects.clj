(ns tasks.projects
  "The projects of the monorepo: those of `projects.edn`, the socle and the monorepo itself, listed there or not.
  None has to be cloned to be known."
  (:require
   [clojure.string  :as str]
   [tasks.clones    :as clones]
   [tasks.progress  :as progress]
   [tasks.propagate :as propagate]))

(defn all
  "The name of every project, the one of its directory in a chantier, from `config`, see [[tasks.propagate/read-config]]."
  [config]
  (vec (distinct (concat (:projects config) [progress/socle clones/monorepo]))))

(defn print-repos
  "Prints the projects a task can be given, those of the monorepo in `root`."
  ([printers] (print-repos printers "."))
  ([{:keys [normalln title]} root]
   (title "Choose one among:")
   (normalln (str/join ", " (sort (all (propagate/read-config root)))))))
