(ns tasks.decisions
  "Every requirement of the socle with how each project applies it, in one file to review them one by one, and the
  opinions of that review given back to the projects, that write them.

  The specs are the source: the text of a requirement is read in the socle, its status and why in the `specs/socle.edn` of
  each project, both as they are in their directory, committed or not (see [[read-project]]). An opinion lives there too, in
  the entry it judges:
  `:avis {:verdict :accord :le \"2026-12-26\" :lu \"…\"}`, `:refus` with its `:commentaire`. Its `:lu` is the
  `auto-build.tasks.socle-registry/digest` of what was read: an opinion on something changed since is no longer one.

  The decisions a project takes in its own specs are apart, by project, with their opinions above each of them
  (see `tasks.spec-decisions`)."
  (:require
   [auto-build.tasks.socle          :as build-socle]
   [auto-build.tasks.socle-registry :as registry]
   [babashka.fs                     :as fs]
   [babashka.process                :as p]
   [cheshire.core                   :as json]
   [clojure.edn                     :as edn]
   [clojure.string                  :as str]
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

(defn- lines [s] (remove str/blank? (str/split-lines (str s))))

(defn- current-branch
  "The branch checked out in `dir`, its commit when there is none."
  [dir]
  (str/trim
   (or (git dir "symbolic-ref" "--short" "-q" "HEAD") (git dir "rev-parse" "--short" "HEAD") "")))

(defn state
  "How far what is read in `dir`, its `files`, is from GitHub: \"non\" when not all committed, \"commit\" when commits the branch
  `published` lacks change them, else \"pousse\"."
  [dir published files]
  (cond
    (seq (lines (apply git dir "status" "--porcelain" "--untracked-files=all" "--" files))) "non"
    (seq (lines (apply git dir "log" "--format=%h" (str published "..HEAD") "--" files))) "commit"
    :else "pousse"))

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
  "The specs among the paths `listed`, one a line, the files of the socle left out: they are read as such."
  [listed]
  (->> (lines listed)
       (filter #(re-matches #"(?:specs/)?[^/]+\.(?:prd|sysreq|arch|domain)" %))
       (remove #(re-find #"^socle_" %))
       distinct
       (sort-by #(.indexOf ["sysreq" "prd" "arch" "domain"] (fs/extension %)))))

(defn- read-specs
  "The decisions of the spec `files`, whose text `text-of` gives."
  [files text-of]
  (vec (for [f files decision (spec-decisions/read-file f (text-of f))] (dissoc decision :start))))

(defn- to-agree
  "The `decision` shown as a choice to agree on, for what `why` tells."
  [decision why]
  (assoc decision
         :choix true
         :en-cours true
         :champs (concat (:champs decision) [["En cours" why]])))

(defn in-progress
  "The decisions `now`, those that are not in `before` marked to be agreed on, unless they are on that very text, followed by
  those removed, unless one of the `messages` of the commits agrees on it. Moved or laid out otherwise, one is the same."
  [before now messages]
  (let [texts #(into #{} (map :h) %)
        ids #(into #{} (map :id) %)
        [known kept] (map texts [before now])
        [former present] (map ids [before now])
        agreed? (fn [{:keys [h avis]}]
                  (and (= "accord"
                          (some-> (:verdict avis)
                                  name))
                       (= h (:lu avis))))
        removal (fn [{:keys [nom h]} date] (str "Retrait accepté : " nom " " date " " h))
        agreed-removals (into #{}
                              (map (fn [[_ nom h]] [nom h]))
                              (re-seq
                               #"(?m)^Retrait accepté : (.+) \d{4}-\d{2}-\d{2} ([0-9a-f]{12})\s*$"
                               (str messages)))]
    (concat
     (for [d now]
       (if (or (known (:h d)) (agreed? d))
         d
         (to-agree d
                   (if (former (:id d))
                     "Modifié dans le dossier, à accepter avant d'être livré."
                     "Ajouté dans le dossier, à accepter avant d'être livré."))))
     (for [d before
           :when (not (or (present (:id d)) (kept (:h d)) (agreed-removals [(:nom d) (:h d)])))]
       (->
         d
         (to-agree
          (str
           "Retiré dans le dossier, ce texte est l'ancien. Accepter, c'est accepter qu'il disparaisse ; un commit le dit : « "
           (removal d "<date>")
           " »"))
         (assoc :titre (str "À retirer : " (:titre d))
                :avis nil
                ;; an agreement on the text is not one on its removal
                :h (registry/fingerprint (str "retrait " (:h d)))))))))

(defn read-project
  "The project in `dir` as it is there, committed or not, `nil` when it has no registry. What its specs change since the
  work left its [[published-ref]] is marked, see [[in-progress]]."
  [dir]
  (git dir "fetch" "-q" "origin")
  (let [registry-file (fs/path dir registry/registry-path)]
    (when (fs/exists? registry-file)
      (let [reg (edn/read-string (slurp (str registry-file)))
            published (published-ref dir)
            start (str/trim (or (git dir "merge-base" "HEAD" published) published))
            text-now #(slurp (str (fs/path dir %)))
            text-before #(git dir "show" (str start ":" %))
            files-before (spec-files (git dir "ls-tree" "-r" "--name-only" start))
            files (filter #(fs/exists? (fs/path dir %))
                          (spec-files
                           (git dir "ls-files" "--cached" "--others" "--exclude-standard")))]
        {:project (project-name dir)
         :dir (str dir)
         :branch (current-branch dir)
         :state
         (state dir published (distinct (concat files files-before [registry/registry-path])))
         :behind (count (lines (git dir "rev-list" (str "HEAD.." published))))
         :sha (str/trim (str (git dir "rev-parse" published)))
         :registry reg
         :propres (doall (in-progress (read-specs files-before text-before)
                                      (read-specs files text-now)
                                      (git dir "log" "--format=%B" (str start "..HEAD"))))
         :own (into {}
                    (comp (filter #(str/ends-with? % ".sysreq"))
                          (map (comp registry/requirements text-now)))
                    files)
         :issues
         (if (some :issue (vals (registry/entries reg))) (issues (project-name dir)) {})}))))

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
  are judged with that rule, once they are agreed."
  [{:keys [propres]
    reg :registry}]
  (let [judged (into #{} (keep :par) (vals (registry/entries reg)))]
    (map #(cond-> %
            (and (judged (:nom %)) (not (:en-cours %))) (assoc :choix false))
         propres)))

(defn- with-socle
  "Calls `f` with the directory of the socle in `root`, as it is there, or a copy of its main when it is not here; `nil`
  when it can't be read."
  [root f]
  (if-let [dir (first (filter #(= "auto-socle" (project-name %)) (project-dirs root)))]
    (f dir)
    (let [tmp (fs/create-temp-dir)]
      (try (when-let [dir (:dir (build-socle/clone! build-socle/socle-url tmp root))] (f dir))
           (finally (fs/delete-tree tmp))))))

(def ^:private states
  {"non" "not committed"
   "commit" "not pushed"
   "pousse" "pushed"})

(defn- tell-states
  "Tells the branch each of `projects` is on, how far its specs are from GitHub, and those that lack published commits."
  [{:keys [normalln errorln]} projects]
  (doseq [{:keys [project branch state]} projects] (normalln project "-" branch "-" (states state)))
  (when-let [late (seq (filter (comp pos? :behind) projects))]
    (errorln "They lack commits published since, rebase them to read those:"
             (str/join ", " (map :project late)))))

(defn write!
  "Writes in `file` the decisions of the projects in `root`, read as they are there. Returns an exit code."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root
   file]
  (title "Decisions of the socle, and how each project applies them")
  (if-let [data (with-socle root
                            (fn [dir]
                              (let [projects (->> (project-dirs root)
                                                  (pmap read-project)
                                                  (remove nil?)
                                                  doall)]
                                (tell-states printers projects)
                                {:propres (into {} (map (juxt :project own-decisions)) projects)
                                 :etat (str (LocalDate/now))
                                 :projets (for [{:keys [project branch state sha]} projects]
                                            {:project project
                                             :branch branch
                                             :sha sha
                                             :etats [{:b branch
                                                      :s state}]})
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

(defn to-write
  "What each project has to write of the `reviews`, `{project {:rules :specs}}`, as `auto-build.tasks.opinions` reads it."
  [reviews]
  (let [rules (update-vals (group-by first (entry-opinions reviews))
                           (partial mapv (fn [[_ id avis]] [id avis])))]
    (reduce (fn [by-project [[project file] opinions]]
              (assoc-in by-project [project :specs file] opinions))
            (update-vals rules #(hash-map :rules %))
            (spec-opinions reviews))))

(defn- have-written!
  "Has the project in `dir` write its `opinions` by its own command, `bb socle --opinions`; returns an exit code."
  [{:keys [normalln errorln uri-str]} project dir opinions]
  (let [f (str (fs/create-temp-file {:suffix ".edn"}))]
    (try (spit f (pr-str opinions))
         (let [{:keys [exit out err]} (p/shell {:dir dir
                                                :out :string
                                                :err :string
                                                :continue true}
                                               "bb" "socle"
                                               "--opinions" f)
               said (str out err)]
           (if (str/includes? said "Unknown option: \"--opinions\"")
             (errorln
              (uri-str project)
              "- nothing written: its auto-build does not know `bb socle --opinions`, update it")
             (do (normalln (uri-str project)) (print said) (flush)))
           exit)
         (finally (fs/delete-if-exists f)))))

(defn apply!
  "Has the opinions of `file`, the reviews of the page as JSON, `{:id :data}` each, written by the projects in `root` they
  are about, each by its own command, in its working copy: nothing is committed. The rules judged are those of the socle
  as it is in `root`. Returns an exit code, a failure when an opinion could not be written."
  [{:keys [title errorln uri-str]
    :as printers}
   root
   file]
  (title "Opinions written in the registries and the specs")
  (let [reviews (flatten (json/parsed-seq (java.io.StringReader. (slurp (str file))) true))
        dirs (into {} (map (juxt project-name identity)) (project-dirs root))]
    (or (with-socle root
                    (fn [socle-dir]
                      (reduce (fn [code [project opinions]]
                                (if-let [dir (get dirs project)]
                                  (max code
                                       (have-written!
                                        printers
                                        project
                                        dir
                                        (assoc opinions :socle (str (fs/canonicalize socle-dir)))))
                                  (do (errorln (uri-str project) "is not here") (max code 1))))
                              0
                              (sort-by key (to-write reviews)))))
        (do (errorln "Can't read the socle") 1))))

(def usage "bb decisions [<file>] | --apply <file>")

(defn parse-args
  "The options of the command line `args`: `{:apply :file}`, or `{:error}`."
  [args]
  (loop [[arg value :as args] args
         opts {}]
    (cond
      (empty? args) opts
      (= "--apply" arg) (if (or (nil? value) (str/starts-with? value "--"))
                          {:error "--apply needs a value"}
                          (recur (drop 2 args) (assoc opts :apply value)))
      (or (str/starts-with? arg "-") (:file opts)) {:error (str "Unexpected " arg)}
      :else (recur (rest args) (assoc opts :file arg)))))

(defn run
  "`bb decisions [<file>]` writes the decisions, the ones of the projects themselves in [[own-file]] beside them,
  `bb decisions --apply <file>` writes back the opinions. The projects and the socle are read as they are in `root`.
  Returns an exit code."
  [{:keys [errorln normalln]
    :as printers}
   root
   args]
  (let [{:keys [error file]
         reviews :apply}
        (parse-args args)
        error (or error (when (and reviews file) (str "Unexpected " file)))]
    (cond
      error (do (errorln error) (normalln "Usage:" usage) 1)
      reviews (apply! printers root reviews)
      :else (write! printers root (or file default-file)))))
