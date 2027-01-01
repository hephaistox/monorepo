(ns tasks.chantier-rules
  "The rules of the socle a chantier is about to deliver, and the projects that did not classify them. Each project reads the socle
  published, and refuses at once a rule missing in its registry: delivered without its classifications, a rule blocks them all."
  (:require
   [auto-build.tasks.ship           :as ship]
   [auto-build.tasks.socle-registry :as registry]
   [babashka.fs                     :as fs]
   [clojure.edn                     :as edn]
   [clojure.string                  :as str]
   [tasks.clones                    :as clones]
   [tasks.progress                  :as progress]
   [tasks.projects                  :as projects]
   [tasks.propagate                 :as propagate]))

(defn unclassified
  "The ids of the rules of the socle in `socle-dir` that apply to a project, by the files its registry `reg` adopts, and are not
  classified there. None for a project without registry, that follows no socle."
  [socle-dir reg]
  (when reg
    (let [{:keys [files]} (registry/applicable-files socle-dir (:adopte reg))
          classified (registry/entries reg)]
      (for [[id {:keys [applicable?]}] (registry/socle-requirements socle-dir files)
            :when (and applicable? (not (contains? classified id)))]
        id))))

(defn- registry-at
  "`{:reg}`, the registry committed at `revision` in the clone `dir`, `nil` when the project has none; `nil` alone when git can't
  read it."
  [dir revision]
  (let [git (fn [& args] (apply ship/sh (str dir) "git" args))
        {:keys [ok? out]} (git "ls-tree" "--name-only" revision "--" registry/registry-path)]
    (cond
      (not ok?) nil
      (str/blank? out) {:reg nil}
      :else (let [{:keys [ok? out]} (git "show" (str revision ":" registry/registry-path))]
              (when ok? {:reg (edn/read-string out)})))))

(defn- published
  "[[registry-at]] of the project `repo` on the branch it receives its commits on, read in its clone `dir`, else in one made in `tmp`."
  [root config repo dir tmp]
  (let [target (propagate/target-branch config repo)]
    (if dir
      (when (:ok? (ship/sh (str dir) "git" "fetch" "-q" "origin"))
        (registry-at dir (str "origin/" target)))
      (some-> (apply clones/clone! root repo target (fs/path tmp repo) clones/light)
              (registry-at "HEAD")))))

(defn blocked
  "What the socle in `socle-dir` would block once delivered: `{:missing {rule [project]} :unread [project]}`, among all the projects
  of the monorepo in `root` and those of the chantier, whose clones are `dirs`, `{repo dir}`. The registry of those `delivered`
  with it is the one they committed; of the others, the one published."
  [root config dirs delivered socle-dir]
  (let [tmp (fs/create-temp-dir)
        repos (sort (into (set (keys dirs)) (remove #{progress/socle}) (projects/all config)))]
    (try (let [read-one (fn [repo] [repo
                                    (if (contains? delivered repo)
                                      (registry-at (dirs repo) "HEAD")
                                      (published root config repo (dirs repo) tmp))])
               registries (mapv deref (mapv #(future (read-one %)) repos))]
           {:missing (reduce (fn [by-rule [rule repo]] (update by-rule rule (fnil conj []) repo))
                             (sorted-map)
                             (for [[repo {:keys [reg]}] registries
                                   rule (unclassified socle-dir reg)]
                               [rule repo]))
            :unread (mapv first (remove second registries))})
         (finally (fs/delete-tree tmp {:force true})))))

(defn tell-blocked!
  "Tells what `blocked` found; is there any?"
  [{:keys [errorln]} {:keys [missing unread]}]
  (doseq [[rule repos] missing]
    (errorln "Rule of the socle not classified:" rule "- in" (str/join ", " repos)))
  (when (seq unread)
    (errorln "Registries not read, their rules may not be classified:" (str/join ", " unread)))
  (boolean (or (seq missing) (seq unread))))
