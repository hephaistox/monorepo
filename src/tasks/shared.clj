(ns tasks.shared
  "The files the projects share, that each one lists in its `ext_src.edn`, copied by the `bb copy` of auto-build."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [tasks.common     :refer [auto-build-dir]]))

(defn copy-beside!
  "Copies in the project in `w` the files its `ext_src.edn` lists, from the projects beside it. The auto-build run is the
  one of the monorepo, as the one `w` pins may not be pushed yet."
  [w]
  (when (fs/exists? (fs/path w "ext_src.edn"))
    ;; printed by this process: several projects are prepared at the same time
    (print
     (:out (p/shell {:dir (str w)
                     :out :string}
                    "bb"
                    "-cp" (str (fs/path auto-build-dir "src"))
                    "-e"
                    (pr-str
                     '(do
                       (require 'auto-build.tasks.copy 'auto-build.echo)
                       (auto-build.tasks.copy/run auto-build.echo/level1-header "ext_src.edn"))))))
    (flush)))

(defn copy!
  "Copies in the monorepo at `root` the files its `ext_src.edn` lists, from the commit of auto-build it pins. auto-build
  reads them beside the project: they are copied from a temporary directory, where links stand for the monorepo and,
  beside it, for that commit."
  [root]
  (let [tmp (fs/create-temp-dir {:prefix "shared"})
        w (fs/path tmp "monorepo")]
    (try (fs/create-dirs w)
         (fs/create-sym-link (fs/path tmp "auto_build") auto-build-dir)
         (doseq [f (fs/list-dir (fs/canonicalize root))]
           (fs/create-sym-link (fs/path w (fs/file-name f)) f))
         (copy-beside! w)
         ;; The links are deleted, not what they stand for
         (finally (fs/delete-tree tmp)))))
