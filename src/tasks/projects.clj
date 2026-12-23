(ns tasks.projects
  "Display local repositories"
  (:require
   [auto-build.project.cfg-mgt :refer [local-repos]]
   [clojure.string             :as str]))

(defn print-repos
  "Prints the projects a task can be given."
  [{:keys [normalln title]
    :as _printers}]
  (title "Choose one among:")
  (normalln (str/join ", " (local-repos "."))))
