(ns tasks.chantier-list
  "Lists the chantiers: `bb chantier list`. For each, its projects, and for each project its branch and what would be lost without
  its clone: commits to deliver, changes not committed, stashes."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [auto-build.tasks.ship       :as ship]
   [babashka.fs                 :as fs]
   [clojure.edn                 :as edn]
   [clojure.string              :as str]
   [tasks.clones                :as clones]
   [tasks.propagate             :as propagate]))

(defn lines
  "What `git` answers to `args` in `dir`, line by line. Throws when it fails: no answer is not « nothing »."
  [dir & args]
  (let [{:keys [ok? out err]} (apply ship/sh dir "git" args)]
    (when-not ok? (throw (ex-info (str "git " (str/join " " args) " - " err) {})))
    (remove str/blank? (str/split-lines out))))

(defn state
  "How the clone in `dir` is, its work arriving on `target`: `{:branch :commits :changes :stashes}`, or its `:error`. What GitHub has
  is read again first, when it answers."
  [dir target]
  (ship/sh dir "git" "fetch" "-q" "origin")
  (try {:branch (or (first (lines dir "branch" "--show-current")) "no branch")
        :commits (count (lines dir "rev-list" (str "origin/" target "..HEAD")))
        :changes (count (lines dir "status" "--porcelain"))
        :stashes (count (lines dir "stash" "list"))}
       (catch clojure.lang.ExceptionInfo e {:error (ex-message e)})))

(defn told
  "The text of a [[state]]."
  [{:keys [branch commits changes stashes error]}]
  (or error
      (str branch
           " - "
           (or (not-empty (str/join ", "
                                    (for [[n text] [[commits "to deliver"]
                                                    [changes "not committed"]
                                                    [stashes "stashed"]]
                                          :when (pos? n)]
                                      (str n " " text))))
               "nothing"))))

(defn- read-chantier
  "The chantier in `dir`: `{:chantier :projects {repo state}}`, or its `:error`. A project declared without its clone, and a clone not
  declared, neither tried nor delivered with the others, are told."
  [config dir]
  (let [chantier (str (fs/file-name dir))
        file (fs/path dir build-chantier/filename)]
    (try
      (when-not (fs/exists? file) (throw (ex-info (str "no " build-chantier/filename) {})))
      (let [{:keys [projects socle]} ;; read as it is: a clone missing would have it refused whole
            (edn/read-string (slurp (str file)))
            declared (set (map (comp str fs/file-name) (remove nil? (cons socle (vals projects)))))
            clones (into {}
                         (for [d (fs/list-dir dir)
                               :when (fs/exists? (fs/path d ".git"))]
                           [(str (fs/file-name d)) (str d)]))]
        {:chantier chantier
         :projects (into (sorted-map)
                         (map (fn [repo] [repo
                                          (if-let [d (clones repo)]
                                            (cond-> (state d (propagate/target-branch config repo))
                                              (not (declared repo)) (assoc :undeclared? true))
                                            {:error "not cloned"})]))
                         (into declared (keys clones)))})
      (catch Exception e
        {:chantier chantier
         :error (ex-message e)}))))

(defn shared
  "The projects in several of `chantiers`, `{repo [chantier]}`."
  [chantiers]
  (into (sorted-map)
        (filter (fn [[_ names]] (next names)))
        (reduce
         (fn [by-repo [repo chantier]] (update by-repo repo (fnil conj []) chantier))
         {}
         (for [{:keys [chantier projects]} chantiers repo (keys projects)] [repo chantier]))))

(defn run
  "Lists the chantiers of the monorepo in `root`. Returns an exit code, a failure when one can't be read."
  [{:keys [title subtitle normalln errorln]} root]
  (let [config (propagate/read-config root)
        dir (fs/path root clones/directory)
        chantiers (->> (when (fs/exists? dir) (filter fs/directory? (sort (fs/list-dir dir))))
                       (mapv #(future (read-chantier config %)))
                       (mapv deref))]
    (title "Chantiers")
    (when (empty? chantiers) (normalln "None is open: bb chantier open"))
    (doseq [{:keys [chantier projects error]} chantiers]
      (subtitle chantier)
      (when error (errorln error))
      (doseq [[repo
               {:keys [undeclared?]
                :as project}]
              projects]
        ((if (or undeclared? (:error project)) errorln normalln)
         (format "%-20s %s%s"
                 repo
                 (told project)
                 (if undeclared? (str " - not declared in " build-chantier/filename) "")))))
    (when-let [several (seq (shared chantiers))]
      (title "In several chantiers, the last one delivered will have to be rebased")
      (doseq [[repo names] several] (normalln (format "%-20s %s" repo (str/join ", " names)))))
    (if (some #(or (:error %) (some :error (vals (:projects %)))) chantiers) 1 0)))
