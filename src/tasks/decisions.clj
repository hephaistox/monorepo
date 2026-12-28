(ns tasks.decisions
  "Every requirement of the socle with how each project applies it, in one file to review them one by one, and the
  opinions of that review written back in the registries.

  The specs are the source: the text of a requirement is read in the socle, its status and why in the `specs/socle.edn` of
  each project, both on their published branch, or on a local branch (see [[branch-of]] and [[read-ref]]). An opinion lives there too, in the entry it judges:
  `:avis {:verdict :accord :le \"2026-12-26\" :lu \"…\"}`, `:refus` with its `:commentaire`. Its `:lu` is the
  `auto-build.tasks.socle-registry/digest` of what was read: an opinion on something changed since is no longer one.

  The decisions a project takes in its own specs are apart, by project, with their opinions above each of them
  (see `tasks.spec-decisions`)."
  (:require
   [auto-build.project.chantier     :as build-chantier]
   [auto-build.tasks.socle          :as build-socle]
   [auto-build.tasks.socle-registry :as registry]
   [babashka.fs                     :as fs]
   [babashka.process                :as p]
   [cheshire.core                   :as json]
   [clojure.edn                     :as edn]
   [clojure.string                  :as str]
   [rewrite-clj.zip                 :as z]
   [tasks.spec-decisions            :as spec-decisions])
  (:import (java.time LocalDate)))

(def default-file
  "Where the decisions are written: it tells private projects, so it is never committed nor published."
  "target/decisions/decisions.json")

;; ********************************************************************************
;; *** Read
;; ********************************************************************************

(defn- one-line
  [s]
  (some-> s
          (str/replace #"\s+" " ")
          str/trim))

(defn rule-parts
  "What the `text` of a requirement says: its statement, why, where it comes from and its priority."
  [text]
  {:enonce (one-line (second (re-find #"(?m)^    \"([^\"]*)\"" text)))
   :pourquoi (one-line (second (re-find #"(?m)^    :: \"([^\"]*)\"" text)))
   :source (one-line (second (re-find #"(?m)^    source \"([^\"]*)\"" text)))
   :priorite (second (re-find #"(?m)^    priority (\S+)" text))})

(defn subjects
  "The subject of each requirement a sysreq `text` defines, the name of the context it is in, and its rank in the file:
  `{id {:sujet :rang}}`."
  [text]
  (->> (re-seq #"(?m)^requirements \"([^\"]*)\"|^  (REQ-[A-Z]+-\d+) \"" text)
       (reduce (fn [[by-id subject] [_ context id]]
                 (if id
                   [(assoc by-id
                           id
                           {:sujet subject
                            :rang (count by-id)})
                    subject]
                   [by-id context]))
               [{} nil])
       first))

(defn- git
  "What git prints for `args` in `dir`, `nil` when it fails."
  [dir & args]
  (let [{:keys [exit out]} (apply p/shell
                                  {:dir (str dir)
                                   :out :string
                                   :err :string
                                   :continue true}
                                  "git"
                                  args)]
    (when (zero? exit) out)))

(defn published-ref
  "The published branch of the project in `dir`: the trial one, `la`, when it has all of main, else main."
  [dir]
  (if (git dir "merge-base" "--is-ancestor" "origin/main" "origin/la") "origin/la" "origin/main"))

(defn read-ref
  "Where the project in `dir` is read: its local `branch`, when it is asked for and holds work not published yet, else
  its [[published-ref]]: a branch once delivered is deleted, or has nothing more."
  [dir branch]
  (let [published (published-ref dir)
        local (str "refs/heads/" branch)]
    (if (and branch
             (git dir "rev-parse" "--verify" "-q" local)
             (not (git dir "merge-base" "--is-ancestor" local published)))
      local
      published)))

(defn- current-branch
  "The branch checked out in `dir`, `nil` when there is none."
  [dir]
  (some-> (git dir "symbolic-ref" "--short" "-q" "HEAD")
          str/trim
          not-empty))

(defn branch-of
  "The local branch to ask [[read-ref]] for, as a function of the directory of a project of `root`: `branch` for every
  one when it is given; else, during a chantier, the one checked out in each of its projects and its socle, and `nil`
  for the others."
  [root branch]
  (let [file (fs/path root build-chantier/filename)]
    (cond
      branch (constantly branch)
      (fs/exists? file) (let [{:keys [projects socle]} (build-chantier/read-file
                                                        (str (fs/canonicalize file)))
                              dirs (into #{} (remove nil?) (cons socle (vals projects)))]
                          (fn [dir] (when (dirs (str (fs/canonicalize dir))) (current-branch dir))))
      :else (constantly nil))))

(defn- short-ref
  "The name of the branch `ref`."
  [ref]
  (str/replace ref #"^(?:origin|refs/heads)/" ""))

(defn- project-name
  "The name on GitHub of the project in `dir`."
  [dir]
  (some->> (git dir "remote" "get-url" "origin")
           str/trim
           (re-find #"([^/:]+?)(?:\.git)?$")
           second))

(defn- issues
  "The issues of the GitHub repository `project` by number, empty when they can't be read."
  [project]
  (let [{:keys [exit out]} (p/shell {:out :string
                                     :err :string
                                     :continue true}
                                    "gh"
                                    "issue" "list"
                                    "-R" (str "hephaistox/" project)
                                    "--state" "all"
                                    "--limit" "1000"
                                    "--json" "number,title,state,body")]
    (if (zero? exit) (into {} (map (juxt :number identity)) (json/parse-string out true)) {})))

(def own-file
  "Where the decisions of the projects themselves are written, beside the ones of the socle."
  "propres.json")

(defn- spec-files
  "The specs of the project in `dir` at `ref`, the files of the socle left out: they are read as such."
  [dir ref]
  (->> (str/split-lines (or (git dir "ls-tree" "-r" "--name-only" ref) ""))
       (filter #(re-matches #"(?:specs/)?[^/]+\.(?:prd|sysreq|arch|domain)" %))
       (remove #(re-find #"^socle_" %))
       (sort-by #(.indexOf ["sysreq" "prd" "arch" "domain"] (fs/extension %)))))

(defn read-project
  "The project in `dir` at its [[read-ref]] for `branch`, `nil` when it has no registry there."
  [dir branch]
  (git dir "fetch" "-q" "origin")
  (let [ref (read-ref dir branch)]
    (when-let [text (git dir "show" (str ref ":" registry/registry-path))]
      (let [reg (edn/read-string text)
            project (project-name dir)
            entries (registry/entries reg)]
        {:project project
         :dir (str dir)
         :branch (short-ref ref)
         :local? (str/starts-with? ref "refs/heads/")
         :behind (parse-long (str/trim
                              (git dir "rev-list" "--count" (str ref ".." (published-ref dir)))))
         :sha (str/trim (git dir "rev-parse" ref))
         :registry reg
         :propres (doall (mapcat (fn [f]
                                   (map
                                    #(dissoc % :start)
                                    (spec-decisions/read-file f (git dir "show" (str ref ":" f)))))
                          (spec-files dir ref)))
         :own (->> (str/split-lines (or (git dir "ls-tree" "-r" "--name-only" ref "specs") ""))
                   (filter #(str/ends-with? % ".sysreq"))
                   (map #(registry/requirements (git dir "show" (str ref ":" %))))
                   (into {}))
         :issues (if (some :issue (vals entries)) (issues project) {})}))))

(defn project-dirs
  "The monorepo in `root` and the git repositories in it."
  [root]
  (cons (str root)
        (->> (fs/list-dir root)
             (filter #(fs/exists? (fs/path % ".git")))
             (map str)
             sort)))

(defn cell
  "How a project applies the requirement `req`, given its `entry`, its `own` requirements and its `issues`."
  [req
   {:keys [statut preuve raison detail issue par le lu avis]
    :as entry}
   own
   issues]
  (let [{:keys [title state body]} (get issues issue)]
    (into {}
          (remove (comp nil? val))
          {:s (if entry (name statut) "non-classee")
           :t (or raison preuve)
           :d (if raison (or preuve detail) detail)
           :le le
           :par par
           :parTexte (some-> (get-in own [par :text])
                             rule-parts
                             :enonce)
           :i issue
           :it title
           :ie state
           :ib (some-> body
                       str/trim
                       not-empty)
           :vieux (when (and entry (not= lu (:fingerprint req))) true)
           :h (registry/digest (:fingerprint req) entry)
           :avis (some-> avis
                         (update :verdict name))})))

(defn decisions
  "The requirements of the socle in `socle-dir`, each with how every one of `projects` it applies to does."
  [socle-dir projects]
  (let [applied (for [{:keys [registry]
                       :as project}
                      projects]
                  (assoc project
                         :files (set (:files (registry/applicable-files socle-dir
                                                                        (:adopte registry))))
                         :entries (registry/entries registry)))
        by-id (into {} (map #(subjects (slurp (str %)))) (fs/glob socle-dir "*.sysreq"))]
    (for [[id
           {:keys [file title text]
            :as req}]
          (registry/socle-requirements socle-dir [])]
      (merge {:id id
              :f file
              :titre title
              :c (into (sorted-map)
                       (for [{:keys [project files entries own issues]} applied
                             :when (files file)]
                         [project (cell req (get entries id) own issues)]))}
             (get by-id id)
             (rule-parts text)))))

(defn own-decisions
  "The decisions of the specs of a project. The requirements setting a rule of the socle aside are no `:choix` there: they
  are judged with that rule."
  [{:keys [propres]
    reg :registry}]
  (let [judged (into #{} (keep :par) (vals (registry/entries reg)))]
    (map #(cond-> %
            (judged (:nom %)) (assoc :choix false))
         propres)))

(defn- local-socle!
  "Copies in `tmp` the socle of `root` at the local branch `branches` gives for it, when [[read-ref]] tells to read it
  there; returns its directory, else `nil`."
  [root branches tmp]
  (when-let [dir (first (filter #(= "auto-socle" (project-name %)) (project-dirs root)))]
    (when-let [branch (branches dir)]
      (git dir "fetch" "-q" "origin")
      (when (str/starts-with? (read-ref dir branch) "refs/heads/")
        (let [to (str (fs/path tmp "socle"))]
          (when (git dir "clone" "-q" "--branch" branch (str (fs/absolutize dir)) to) to))))))

(defn- with-socle
  "Calls `f` with a directory holding the socle, at the local branch `branches` gives for it or its main; `nil` when it
  can't be read."
  [root branches f]
  (let [tmp (fs/create-temp-dir)]
    (try (when-let [dir (or (local-socle! root branches tmp)
                            (:dir (build-socle/clone! build-socle/socle-url tmp root)))]
           (f dir))
         (finally (fs/delete-tree tmp)))))

(defn- tell-branches
  "Tells which `projects` were read on a local branch, and which, and those of them late on what is published."
  [{:keys [normalln errorln]} projects]
  (let [names #(str/join ", " (map :project %))
        {on-branch true
         published false}
        (group-by :local? projects)]
    (normalln
     "Read on their local branch, not published yet:"
     (if on-branch (str/join ", " (map #(str (:project %) " (" (:branch %) ")") on-branch)) "none"))
    (when published
      (normalln "Read as published, nothing committed on a local branch to read:"
                (names published)))
    (when-let [late (seq (filter (comp pos? :behind) on-branch))]
      (errorln "Their local branch lacks commits published since, rebase it to read them:"
               (names late)))))

(defn write!
  "Writes in `file` the decisions of the projects in `root`, read on the local branch [[branch-of]] gives for each when it
  holds work not published. Returns an exit code."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root
   file
   branch]
  (title "Decisions of the socle, and how each project applies them")
  (if-let [data (with-socle
                 root
                 (branch-of root branch)
                 (fn [dir]
                   (let [branches (branch-of root branch)
                         projects (->> (project-dirs root)
                                       (pmap #(read-project % (branches %)))
                                       (remove nil?)
                                       doall)]
                     (when (or branch (fs/exists? (fs/path root build-chantier/filename)))
                       (tell-branches printers projects))
                     {:propres (into {} (map (juxt :project own-decisions)) projects)
                      :etat (str (LocalDate/now))
                      :projets (map #(select-keys % [:project :branch :local? :sha]) projects)
                      :regles (doall (decisions dir projects))})))]
    (do (fs/create-dirs (fs/parent (fs/absolutize file)))
        (spit (str file) (json/generate-string (dissoc data :propres)))
        (spit (str (fs/path (fs/parent (fs/absolutize file)) own-file))
              (json/generate-string (:propres data)))
        (normalln (count (:regles data))
                  "decisions of" (count (:projets data))
                  "projects written in" (uri-str (str file)))
        (normalln (count (mapcat val (:propres data)))
                  "decisions of their own specs written beside it, in"
                  (uri-str own-file))
        0)
    (do (errorln "Can't read the socle") 1)))

;; ********************************************************************************
;; *** Write back
;; ********************************************************************************

(defn entry-opinions
  "The opinions on the entries of each project in `reviews`, the decisions judged on the page: `[project id avis]` each.
  An agreement is on every project; a refusal on those it names (`:non`), or on all when it names none."
  [reviews]
  (for [{:keys [id data]} (remove (comp :d :data) reviews)
        :let [{:keys [v c le lu non]} data
              refused (set (or (seq non) (map name (keys lu))))]
        :when (#{"accord" "refus"} v)
        [project h] (sort-by key lu)
        :let [project (name project)]
        :when (or (= "accord" v) (refused project))]
    [project
     id
     (cond-> {:verdict (keyword v)
              :le le
              :lu h}
       (not (str/blank? c)) (assoc :commentaire (str/trim c)))]))

(defn write-opinions
  "The registry `text` with the opinions `by-id` in its entries, and what became of each: `:written`, `:same`, or
  `:changed` when the entry is no longer the one judged, then left alone. `rules` are the requirements of the socle."
  [text rules by-id]
  (reduce (fn [[text outcomes] [id avis]]
            (let [[file entry] (some (fn [[file entries]] (when-let [e (get entries id)] [file e]))
                                     (:exigences (edn/read-string text)))
                  outcome (cond
                            (or (nil? entry)
                                (not= (:lu avis)
                                      (registry/digest (:fingerprint (get rules id)) entry)))
                            :changed
                            (= avis (:avis entry)) :same
                            :else :written)]
              [(if (= :written outcome)
                 (-> (z/of-string text)
                     (z/get :exigences)
                     (z/get file)
                     (z/get id)
                     (z/assoc :avis avis)
                     z/root-string)
                 text)
               (assoc outcomes id outcome)]))
          [text {}]
          by-id))

(defn spec-opinions
  "The opinions of `reviews` on the decisions of the projects themselves: `{[project file] [[id avis] …]}`."
  [reviews]
  (->> (for [{{:keys [v c le lu d]} :data} reviews
             :when (and d (#{"accord" "refus"} v))
             :let [{:keys [p f id]} d]]
         [[p f]
          [id {:verdict (keyword v)
               :le le
               :lu (get lu (keyword p))
               :commentaire c}]])
       (reduce (fn [by-file [k opinion]] (update by-file k (fnil conj []) opinion)) (sorted-map))))

(defn- apply-to-specs!
  "Writes the opinions `by-file` in the specs of the projects, `dirs` giving the directory of each. Returns an exit code."
  [{:keys [normalln errorln uri-str]} dirs by-file]
  (reduce (fn [code [[project file] opinions]]
            (let [f (some-> (get dirs project)
                            (fs/path file))]
              (if-not (and f (fs/exists? f))
                (do (errorln (uri-str project) "has no" (uri-str file) "here") 1)
                (let [before (slurp (str f))
                      [after outcomes] (spec-decisions/write-opinions file before opinions)
                      names (into {} (map (juxt :id :nom)) (spec-decisions/read-file file before))
                      changed (for [[id outcome] outcomes
                                    :when (= :changed outcome)]
                                (get names id "a decision gone"))]
                  (when (not= before after) (spit (str f) after))
                  (normalln (uri-str project)
                            (uri-str file)
                            (count (filter #{:written} (vals outcomes)))
                            "written,"
                            (count (filter #{:same} (vals outcomes)))
                            "already there")
                  (if (seq changed)
                    (do (errorln (uri-str project)
                                 (uri-str file)
                                 "not written, the decision here is not the one judged:"
                                 (str/join ", " (sort changed)))
                        1)
                    code)))))
          0
          by-file))

(defn apply!
  "Writes the opinions of `file`, the reviews of the page as JSON, `{:id :data}` each, in the registries and the specs of the projects in
  `root`, in their working copy: nothing is committed. The rules judged are those of the socle at the local branch [[branch-of]] gives for it. Returns an exit code, a failure when an opinion could not be
  written."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root
   file
   branch]
  (title "Opinions written in the registries and the specs")
  (let [reviews (flatten (json/parsed-seq (java.io.StringReader. (slurp (str file))) true))
        by-project (group-by first (entry-opinions reviews))
        dirs (into {} (map (juxt project-name identity)) (project-dirs root))
        code
        (with-socle
         root
         (branch-of root branch)
         (fn [socle-dir]
           (let [rules (registry/socle-requirements socle-dir [])]
             (reduce
              (fn [code [project opinions]]
                (let [f (some-> (get dirs project)
                                (fs/path registry/registry-path))]
                  (if-not (and f (fs/exists? f))
                    (do (errorln (uri-str project) "has no registry here") 1)
                    (let [before (slurp (str f))
                          [after outcomes]
                          (write-opinions before rules (map (fn [[_ id avis]] [id avis]) opinions))
                          by-outcome (group-by val outcomes)
                          changed (sort (keys (:changed by-outcome)))]
                      (when (not= before after) (spit (str f) after))
                      (normalln (uri-str project)
                                (count (:written by-outcome))
                                "written,"
                                (count (:same by-outcome))
                                "already there")
                      (if (seq changed)
                        (do (errorln (uri-str project)
                                     "not written, the entry here is not the one judged:"
                                     (str/join ", " changed))
                            1)
                        code)))))
              0
              (sort-by key by-project)))))]
    (if code
      (max code (apply-to-specs! printers dirs (spec-opinions reviews)))
      (do (errorln "Can't read the socle") 1))))

(def usage "bb decisions [--branch <name>] [<file>] | --apply <file> [--branch <name>]")

(defn parse-args
  "The options of the command line `args`: `{:apply :branch :file}`, or `{:error}`."
  [args]
  (loop [[arg value :as args] args
         opts {}]
    (cond
      (empty? args) opts
      (#{"--apply" "--branch"} arg) (if (or (nil? value) (str/starts-with? value "--"))
                                      {:error (str arg " needs a value")}
                                      (recur (drop 2 args)
                                             (assoc opts (keyword (subs arg 2)) value)))
      (or (str/starts-with? arg "-") (:file opts)) {:error (str "Unexpected " arg)}
      :else (recur (rest args) (assoc opts :file arg)))))

(defn run
  "`bb decisions [<file>]` writes the decisions, the ones of the projects themselves in [[own-file]] beside them,
  `bb decisions --apply <file>` writes back the opinions. With `--branch <name>`, the projects and the socle having that
  local branch are read there; without it, those of a chantier are on the branch checked out. Returns an exit code."
  [{:keys [errorln normalln]
    :as printers}
   root
   args]
  (let [{:keys [error file branch]
         reviews :apply}
        (parse-args args)
        error (or error (when (and reviews file) (str "Unexpected " file)))]
    (cond
      error (do (errorln error) (normalln "Usage:" usage) 1)
      reviews (apply! printers root reviews branch)
      :else (write! printers root (or file default-file) branch))))
