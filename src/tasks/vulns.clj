(ns tasks.vulns
  "`bb vulns`: the one of auto-build, which reads the `deps.edn` of a project. The monorepo has none: what runs codox,
  taken from auto-build by `tasks.docs`, is given to it in a directory of its own."
  (:require
   [auto-build.tasks.vulns :as build-vulns]
   [babashka.fs            :as fs]
   [tasks.docs             :as docs]))

(defn with-codox
  "`(f dir)`, `dir` being a temporary directory with the `bb.edn` and the advisories accepted of the project in `app-dir`, and
  what runs codox in an alias of its `deps.edn`."
  [app-dir f]
  (let [dir (fs/create-temp-dir {:prefix "vulns"})]
    (try (doseq [file ["bb.edn" "vulns-ignore.edn"]
                 :let [from (fs/path app-dir file)]
                 :when (fs/exists? from)]
           (fs/copy from dir))
         (spit (str (fs/path dir "deps.edn")) (pr-str (docs/codox-deps)))
         (f (str dir))
         (finally (fs/delete-tree dir)))))

(defn run
  "Tells the published vulnerabilities of the tools of the chain, of auto-build, of codox and of the third-party steps.
  Returns an exit code."
  [printers app-dir]
  (with-codox app-dir #(build-vulns/vulns printers % {:chain-dir app-dir})))
