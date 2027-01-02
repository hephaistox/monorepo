(ns tasks.docs
  "Writes the documentation of the monorepo, that its chain publishes on GitHub Pages: the code of the tasks read by
  codox, the pages written by hand in `docs/codox/` with their images, and the Specy models of `specs/` as pages.

  codox and its version are those of the `:codox` alias of auto-build (REQ-OTL-001): nothing to keep up to date here."
  (:require
   [auto-build.os.cmd     :as build-cmd]
   [auto-build.tasks.docs :as build-docs]
   [babashka.fs           :as fs]
   [babashka.process      :as p]
   [clojure.edn           :as edn]
   [tasks.common          :refer [auto-build-dir]]))

(def site-dir "Directory of the documentation, ignored by git." "target/site")

(defn hand-pages
  "The markdown pages written by hand in `dir`, sorted."
  [dir]
  (when (fs/directory? dir) (sort (map str (fs/glob dir "*.md")))))

(defn copy-images!
  "Copies next to the pages, in `to-dir`, the images of `dir` they show: codox only takes the pages."
  [dir to-dir]
  (when (fs/directory? dir)
    (doseq [image (fs/glob dir "*.svg")] (fs/copy image to-dir {:replace-existing true}))))

(defn codox-alias
  "The codox alias of the monorepo, from `build-deps`, the content of the `deps.edn` of auto-build."
  [build-deps]
  (->
    (get-in build-deps [:aliases :codox])
    (assoc
     :exec-args
     {:name "Hephaistox monorepo"
      :description
      "Makes the Hephaistox projects evolve together: tries a change in the projects using it, then delivers it."
      :metadata {:doc/format :markdown}
      :source-paths ["src"]
      :source-uri "https://github.com/hephaistox/monorepo/blob/{git-commit}/{filepath}#L{line}"})))

(defn- build-deps
  "The `deps.edn` of auto-build."
  []
  (edn/read-string (slurp (str (fs/path auto-build-dir "deps.edn")))))

(defn codox-deps
  "The `deps.edn` of what runs codox: its vulnerabilities are looked up too (socle:REQ-MAJ-004), see `tasks.vulns`."
  []
  (let [deps (build-deps)]
    {:aliases {:codox (select-keys (codox-alias deps) [:extra-deps])}
     :mvn/repos (:mvn/repos deps)}))

(defn- codox
  "Runs codox with the pages `pages`. The code is read with the libraries of `bb.edn` and those babashka embeds."
  [pages]
  (let [bb-deps (edn/read-string (:out (p/shell {:out :string} "bb print-deps --format deps")))
        build-deps (build-deps)]
    (:exit (p/shell {:continue true}
                    "clojure"
                    "-Sdeps"
                    (pr-str (-> bb-deps
                                (assoc-in [:aliases :codox] (codox-alias build-deps))
                                (assoc :mvn/repos (:mvn/repos build-deps))))
                    "-X:codox"
                    ":output-path" (pr-str site-dir)
                    ":doc-files" (pr-str pages)))))

(defn run
  "Writes the documentation in [[site-dir]], emptied first. Returns an exit code: a model that can't be converted, or
  no model at all, stops before codox."
  [{:keys [title normalln errorln uri-str]
    :as printers}]
  (title "Documentation")
  (let [tmp (str (fs/create-temp-dir {:prefix "docs"}))
        {:keys [status specy-pages]
         :as res}
        (build-docs/specy-pages {:status :success} printers "." tmp)]
    (cond
      (not= :success status) (build-cmd/status-to-exit-code res printers "Documentation")
      (empty? specy-pages) (do (errorln "No Specy model in" (uri-str build-docs/specy-dir)) 1)
      :else (do (fs/delete-tree site-dir)
                (let [exit (codox (into (vec (hand-pages build-docs/doc-dir)) specy-pages))]
                  (when (zero? exit)
                    (copy-images! build-docs/doc-dir site-dir)
                    (normalln "Written in" (uri-str site-dir)))
                  exit)))))
