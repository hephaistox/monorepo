(ns tasks.decisions
  "Every requirement of the socle with how each project applies it, in one file to review them one by one, and the
  opinions of that review given back to the projects, that write them.

  The specs are the source: the text of a requirement is read in the socle, its status and why in the `specs/socle.edn` of
  each project. `bb decisions` reads what is published, on GitHub, and every chantier open; in a chantier, it reads its clones, and only
  tells what they change (see [[read-clone]]). An opinion lives there too, in the entry it judges:
  `:avis {:verdict :accord :le \"2026-12-26\" :lu \"…\"}`, `:refus` with its `:commentaire`. Its `:lu` is the
  `auto-build.tasks.socle-registry/digest` of what was read: an opinion on something changed since is no longer one.

  The decisions a project takes in its own specs are apart, by project, with their opinions above each of them
  (see `tasks.spec-decisions`)."
  (:require
   [auto-build.tasks.socle-registry :as registry]
   [babashka.fs                     :as fs]
   [babashka.process                :as p]
   [cheshire.core                   :as json]
   [clojure.edn                     :as edn]
   [clojure.string                  :as str]
   [tasks.clones                    :as clones]
   [tasks.progress                  :as progress]
   [tasks.projects                  :as projects]
   [tasks.propagate                 :as propagate]
   [tasks.spec-decisions            :as spec-decisions])
  (:import (java.time Instant LocalDate)
           (java.time.temporal ChronoUnit)))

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
  "The specs among the paths `listed`, one a line; the files of the rules of the socle only when `rules?`."
  [rules? listed]
  (->> (lines listed)
       (filter #(re-matches #"(?:specs/)?[^/]+\.(?:prd|sysreq|arch|domain)" %))
       (remove #(and (not rules?) (re-find #"^socle_" %)))
       distinct
       (sort-by #(.indexOf ["sysreq" "prd" "arch" "domain"] (fs/extension %)))))

(defn- read-specs
  "The decisions of the spec `files`, whose text `text-of` gives."
  [files text-of]
  (vec (for [f files decision (spec-decisions/read-file f (text-of f))] (dissoc decision :start))))

(defn- to-agree
  "The `decision` shown as one to agree on, for what `why` tells."
  [decision why]
  (assoc decision :en-cours true :champs (concat (:champs decision) [["En cours" why]])))

(defn changes
  "What the decisions `now` of a project change from those `before`, all shown as choices: those added, those modified with their
  former text, `:avant`, and those removed, `:retrait` being what a commit says to agree on it. They are to be agreed on,
  `:en-cours`, unless they are on that very text, or one of the `messages` of the commits agrees on the removal. Moved or laid out
  otherwise, one is the same."
  [before now messages]
  (let [[known kept] (map #(into #{} (map :h) %) [before now])
        [former present] (map #(into {} (map (juxt :id identity)) %) [before now])
        agreed? (fn [{:keys [h avis]}]
                  (and (= "accord"
                          (some-> (:verdict avis)
                                  name))
                       (= h (:lu avis))))
        agreed-removals (into {}
                              (map (fn [[_ nom le h]] [[nom h] le]))
                              (re-seq
                               #"(?m)^Retrait accepté : (.+) (\d{4}-\d{2}-\d{2}) ([0-9a-f]{12})\s*$"
                               (str messages)))]
    (concat
     (for [d now
           :when (not (known (:h d)))
           :let [old (former (:id d))
                 d (cond-> (assoc d :choix true)
                     old (assoc :avant (select-keys old [:titre :enonce :champs :texte])))]]
       (if (agreed? d)
         d
         (to-agree d
                   (if old
                     "Modifié dans le chantier, à accepter avant d'être livré."
                     "Ajouté dans le chantier, à accepter avant d'être livré."))))
     (for [{:keys [nom h]
            :as d}
           before
           :when (not (or (present (:id d)) (kept h)))
           :let [;; an agreement on the text is not one on its removal
                 removal-h (registry/fingerprint (str "retrait " h))
                 le (agreed-removals [nom h])
                 line (str "Retrait accepté : " nom " <date> " h)
                 d (assoc d
                          :choix true
                          :titre (str "À retirer : " (:titre d))
                          :retrait line
                          :h removal-h
                          :avis (when le
                                  {:verdict :accord
                                   :le le
                                   :lu removal-h}))]]
       (if le
         d
         (to-agree
          d
          (str
           "Retiré dans le chantier, ce texte est l'ancien. Accepter, c'est accepter qu'il disparaisse ; un commit le dit : « "
           line
           " »")))))))

(defn changed-entries
  "The ids of the rules of the socle the registry `now` applies otherwise than `before`, opinions and dates left out."
  [before now]
  (let [[before now] (map registry/entries [before now])]
    (into (sorted-set)
          (filter #(not= (registry/digest nil (before %)) (registry/digest nil (now %))))
          (concat (keys before) (keys now)))))

(defn- own-requirements
  [files text-of]
  (into {}
        (comp (filter #(str/ends-with? % ".sysreq")) (map (comp registry/requirements text-of)))
        files))

(defn- issues-of
  "The issues of the `project` when its registry `reg` cites some."
  [project reg]
  (if (some :issue (vals (registry/entries reg))) (issues project) {}))

(defn read-clone
  "The project in `dir` as it is there, committed or not, and left as it is; `nil` when it has no registry. What it changes since it
  left the branch `published`: `:propres`, see [[changes]], for its specs, and `:changed`, see [[changed-entries]], for its
  registry. The rules of the socle are specs of the socle there, with their removals."
  [dir published]
  (let [registry-file (fs/path dir registry/registry-path)]
    (when (fs/exists? registry-file)
      (let [project (project-name dir)
            reg (edn/read-string (slurp (str registry-file)))
            start (str/trim (or (git dir "merge-base" "HEAD" published) published))
            text-now #(slurp (str (fs/path dir %)))
            text-before #(git dir "show" (str start ":" %))
            specs (partial spec-files (= progress/socle project))
            files-before (specs (git dir "ls-tree" "-r" "--name-only" start))
            files (filter #(fs/exists? (fs/path dir %))
                          (specs (git dir "ls-files" "--cached" "--others" "--exclude-standard")))
            reg-before (edn/read-string (or (text-before registry/registry-path) "{}"))]
        {:project project
         :dir (str dir)
         :branch (current-branch dir)
         :state
         (state dir published (distinct (concat files files-before [registry/registry-path])))
         :behind (count (lines (git dir "rev-list" (str "HEAD.." published))))
         :sha (str/trim (str (git dir "rev-parse" published)))
         :registry reg
         :registry-before reg-before
         :changed (changed-entries reg-before reg)
         :propres (doall (changes (read-specs files-before text-before)
                                  (read-specs files text-now)
                                  (git dir "log" "--format=%B" (str start "..HEAD"))))
         :own (own-requirements files text-now)}))))

(defn read-published
  "The project whose clone in `dir` is on its published branch: as it is there, `nil` when it has no registry. Nothing has to be
  checked out."
  [dir]
  (when-let [text (git dir "show" (str "HEAD:" registry/registry-path))]
    (let [project (project-name dir)
          reg (edn/read-string text)
          text-of #(git dir "show" (str "HEAD:" %))
          files (spec-files false (git dir "ls-tree" "-r" "--name-only" "HEAD"))]
      {:project project
       :dir (str dir)
       :branch (current-branch dir)
       :state "pousse"
       :sha (str/trim (str (git dir "rev-parse" "HEAD")))
       :registry reg
       :propres (read-specs files text-of)
       :own (own-requirements files text-of)
       :issues (issues-of project reg)})))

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

(defn- with-socle
  "Calls `f` with the directory of the socle: its clone among `dirs`, `{project dir}`, those of a chantier of the monorepo in
  `root`, as it is there, or what is published when the chantier is without it; `nil` when it can't be read."
  [root dirs f]
  (if-let [dir (dirs progress/socle)]
    (f dir)
    (let [tmp (fs/create-temp-dir)]
      (try (some->
             (clones/clone! root progress/socle "main" (fs/path tmp progress/socle) "--depth" "1")
             f)
           (finally (fs/delete-tree tmp {:force true}))))))

(def ^:private states
  {"non" "not committed"
   "commit" "not pushed"
   "pousse" "pushed"})

(defn- data-of
  "What is written of `projects`, given how they apply the rules, `regles`, and their own decisions, `propres`."
  [projects regles propres]
  {:propres propres
   :etat (str (LocalDate/now))
   ;; the review page tells it: the opinions are given on what was read then
   :genere (str (.truncatedTo (Instant/now) ChronoUnit/SECONDS))
   :projets (for [{:keys [project branch state sha]} projects]
              {:project project
               :branch branch
               :sha sha
               :etats [{:b branch
                        :s state}]})
   :regles (doall regles)})

(defn- published
  "What is published of every project of the monorepo in `root`, itself included, see [[data-of]]; `nil` when one can't be read."
  [{:keys [errorln]} root]
  (let [config (propagate/read-config root)
        tmp (fs/create-temp-dir)]
    (try (let [dirs (->> (projects/all config)
                         (mapv (fn [repo]
                                 (future [repo
                                          (apply clones/clone!
                                                 root
                                                 repo
                                                 (propagate/target-branch config repo)
                                                 (fs/path tmp repo)
                                                 ;; its files are read where they are
                                                 (if (= progress/socle repo)
                                                   ["--depth" "1"]
                                                   clones/light))])))
                         (mapv deref))]
           (if-let [unread (seq (map first (remove second dirs)))]
             (errorln "Can't read on GitHub:" (str/join ", " unread))
             (let [projects (->> dirs
                                 (pmap (comp read-published second))
                                 (remove nil?)
                                 doall)]
               (data-of projects
                        (decisions ((into {} dirs) progress/socle) projects)
                        (into {} (map (juxt :project (comp doall own-decisions))) projects)))))
         (finally (fs/delete-tree tmp {:force true})))))

(defn- arrival
  "The branch on GitHub the clone of `repo` leaves from, as its clone knows it."
  [config repo]
  (str "origin/" (propagate/target-branch config repo)))

(defn- reader
  "A function giving what [[read-clone]] does of the clone of a `repo` in a `dir`, each read once: every chantier is compared with all the
  others. What is published is asked to GitHub first."
  [{:keys [errorln]} config]
  (let [clones (atom {})]
    (fn [repo dir]
      (-> clones
          (swap! update
            (str dir)
            #(or %
                 (delay (when-not (git dir "fetch" "-q" "origin")
                          (errorln repo
                                   "- GitHub does not answer, compared with what was last read"))
                        (read-clone dir (arrival config repo)))))
          (get (str dir))
          deref))))

(defn- elsewhere
  "What the other chantiers open in `root` change in the projects of `repos`: `{[project id] {chantier clone}}`, the id of a decision of
  its specs or of a rule of the socle, and the clone being what `read!` gives, see [[reader]]."
  [root read! chantier repos]
  (reduce
   (fn [found
        [other
         {:keys [project propres changed]
          :as clone}]]
     (reduce #(assoc-in %1 [[project %2] other] clone) found (concat (map :id propres) changed)))
   {}
   (->> (clones/works root)
        (filter #(and (:chantier %) (not= chantier (:chantier %)) ((set repos) (:repo %))))
        (pmap (fn [{:keys [repo dir]
                    other :chantier}]
                [other (read! repo dir)]))
        doall)))

(defn- changed-rules
  "The `regles` that `projects` of a chantier apply otherwise, each with those projects only and, in `:avant`, how they did."
  [regles projects]
  (let [by-name (into {} (map (juxt :project identity)) projects)]
    (for [{:keys [id]
           :as rule}
          regles
          :let [cells (into (sorted-map)
                            (for [[project applied] (:c rule)
                                  :let [{:keys [changed registry-before own]} (by-name project)]
                                  :when (changed id)]
                              [project
                               (assoc applied
                                      :avant
                                      (->
                                        (cell {} (get (registry/entries registry-before) id) own {})
                                        (select-keys [:s :t :d])))]))]
          :when (seq cells)]
      (assoc rule :c cells))))

(defn- of-chantier
  "What the `chantier`, whose clones are `dirs`, `{repo dir}`, changes, see [[data-of]]; `nil` when the socle can't be read. What another
  chantier changes too has its name, in `:aussi`, and is told. The clones are read by `read!`, see [[reader]]."
  [{:keys [normalln errorln]} root read! chantier dirs]
  (let [projects (->> dirs
                      (pmap (fn [[repo dir]]
                              (when-let [{:keys [project registry]
                                          :as clone}
                                         (read! repo dir)]
                                (assoc clone :issues (issues-of project registry)))))
                      (remove nil?)
                      (sort-by :project)
                      doall)
        others (elsewhere root read! chantier (keys dirs))
        also (fn [project id] (sort (keys (others [project id]))))
        with-others (fn [found names]
                      (cond-> found
                        (seq names) (assoc :aussi names)))]
    (when-let [data (with-socle
                     root
                     (into {} (map (juxt :project :dir)) projects)
                     (fn [socle-dir]
                       (data-of
                        projects
                        (for [{:keys [id c]
                               :as rule}
                              (changed-rules (decisions socle-dir projects) projects)]
                          (with-others rule (sort (distinct (mapcat #(also % id) (keys c))))))
                        (into {}
                              (for [{:keys [project propres]} projects]
                                [project
                                 (mapv #(with-others % (also project (:id %))) propres)])))))]
      (when-let [late (seq (filter (comp pos? :behind) projects))]
        (normalln "They lack commits published since:" (str/join ", " (map :project late))))
      (doseq [{:keys [aussi nom titre id]} (concat (:regles data) (mapcat val (:propres data)))
              :when aussi]
        (errorln "Changed too in" (str (str/join ", " aussi) ":") (or nom id) titre))
      (assoc data :chantier chantier))))

(def ^:private chantiers-file
  "The names of the chantiers open, for the review page."
  "chantiers.json")

(defn- save!
  "Writes `data` in `file`, and the decisions of the projects themselves in `own`, beside it."
  [{:keys [normalln uri-str]} file own data]
  (let [file (fs/absolutize file)
        propres (:propres data)]
    (doseq [{:keys [project etats]} (:projets data)
            {:keys [b s]} etats]
      (normalln project "-" b "-" (states s)))
    (fs/create-dirs (fs/parent file))
    (spit (str file) (json/generate-string (dissoc data :propres)))
    (spit (str (fs/path (fs/parent file) own)) (json/generate-string propres))
    (normalln (count (:regles data))
              "decisions of" (count (:projets data))
              "projects written in" (uri-str (str file)))
    (normalln (count (mapcat val propres))
              "decisions of their own specs written beside it, in"
              (uri-str own))))

(defn- chantier-title [chantier] (str "Decisions the chantier " chantier " changes"))

(defn- of-chantiers
  "What each chantier open in `root` changes, `[[chantier data]]`, data being `nil` for one that can't be read. They are read at the same
  time: what is told of one starts with its name."
  [printers root]
  (let [works (filter :chantier (clones/works root))
        dirs (group-by :chantier works)
        read! (reader printers (propagate/read-config root))
        named (fn [chantier]
                (reduce (fn [told k] (update told k (fn [tell] (partial tell (str chantier ":")))))
                        printers
                        [:normalln :errorln]))]
    (dorun (pmap (fn [{:keys [repo dir]}] (read! repo dir)) works))
    (->> (clones/chantiers root)
         (pmap (fn [chantier] [chantier
                               (of-chantier (named chantier)
                                            root
                                            read!
                                            chantier
                                            (into {} (map (juxt :repo :dir)) (dirs chantier)))]))
         doall)))

(defn- save-all!
  "Writes in `file` what is published, `data`, and beside it what each of the `chantiers`, `[[chantier data]]`, changes, and the list of
  them, under the names the review page reads. Those of a chantier closed since are removed."
  [{:keys [title normalln uri-str]
    :as printers}
   file
   data
   chantiers]
  (let [dir (fs/parent (fs/absolutize file))]
    (when (fs/exists? dir) (run! fs/delete (fs/glob dir "chantier-*.json")))
    (title "Written for the review page")
    (save! printers file own-file data)
    (doseq [[chantier changed] chantiers
            :let [named #(str "chantier-" chantier "-" %)]]
      (save! printers (fs/path dir (named "decisions.json")) (named own-file) changed))
    (spit (str (fs/path dir chantiers-file)) (json/generate-string (map first chantiers)))
    (normalln (count chantiers) "chantiers open, listed in" (uri-str chantiers-file))))

(defn write!
  "Writes in `file` what the `chantier` changes, its clones being `dirs`, `{repo dir}`. Without one, the decisions published by the
  projects of the monorepo in `root`, and beside them what every chantier open changes: all or nothing, for the review page to miss
  none. Returns an exit code."
  [{:keys [title errorln]
    :as printers}
   root
   {:keys [chantier dirs]}
   file]
  (title (if chantier
           (chantier-title chantier)
           "Decisions of the socle, and how each project applies them"))
  (let [open (when-not chantier (future (of-chantiers printers root)))
        data
        (if chantier
          (of-chantier printers root (reader printers (propagate/read-config root)) chantier dirs)
          (published printers root))
        chantiers (when open @open)
        unread (seq (map first (remove second chantiers)))]
    (cond
      (not data) (do (errorln "Can't read the socle and every project, nothing is written") 1)
      unread
      (do (errorln "Can't read the chantiers" (str (str/join ", " unread) ",") "nothing is written")
          1)
      chantier (do (save! printers file own-file data) 0)
      :else (do (save-all! printers file data chantiers) 0))))

;; ********************************************************************************
;; *** Write back
;; ********************************************************************************

(defn every-opinion
  "The `reviews` with one review by text judged: the page keeps, in `:deja`, the opinions given on the other texts of a decision, the
  published one and those of the chantiers. The last one given comes last. Each project writes only the one on its text."
  [reviews]
  (for [{:keys [data]
         :as review}
        reviews
        opinion (concat (reverse (:deja data)) [(dissoc data :deja)])]
    (assoc review
           :data
           (cond-> opinion
             (:d data) (assoc :d (:d data))))))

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
  "The opinions of `reviews` on the decisions of the projects themselves: `{[project file] [[id avis] …]}`. `:corrige`, in one, is the
  text written by who agrees, see [[correct!]]."
  [reviews]
  (->> (for [{{:keys [v c le lu d corrige]} :data} reviews
             :when (and d (#{"accord" "refus"} v))
             :let [{:keys [p f id]} d]]
         [[p f]
          [id
           (cond-> {:verdict (keyword v)
                    :le le
                    :lu (get lu (keyword p))
                    :commentaire c}
             ;; whoever refuses a text does not correct it
             (and (= "accord" v) (seq corrige)) (assoc :corrige corrige))]])
       (reduce (fn [by-file [k opinion]] (update by-file k (fnil conj []) opinion)) (sorted-map))))

(defn to-write
  "What each project has to write of the `reviews`, `{project {:rules :specs}}`, as `auto-build.tasks.opinions` reads it."
  [all]
  (let [reviews (every-opinion all)
        rules (update-vals (group-by first (entry-opinions reviews))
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

(defn specy-refusal
  "Why specy refuses `text` as the spec `file` of the project in `dir`, `nil` when it reads it. The text is read beside a copy of the
  other specs: the project is left alone."
  [dir file text]
  (let [tmp (fs/create-temp-dir)
        f (fs/path tmp (fs/file-name file))]
    (try (doseq [spec (fs/glob (fs/parent (fs/path dir file)) "*.{prd,sysreq,arch,domain}")]
           (fs/copy spec tmp))
         (spit (str f) text)
         (let [{:keys [exit out err]} (p/shell {:out :string
                                                :err :string
                                                :continue true}
                                               "specy"
                                               "validate"
                                               (str f))]
           (when-not (zero? exit)
             (or (some-> (first (lines (str err "\n" out)))
                         (str/replace (str tmp "/") ""))
                 "it says nothing")))
         (catch java.io.IOException _ "specy can't be run here")
         (finally (fs/delete-tree tmp {:force true})))))

(defn- correct!
  "Writes in the spec `file` of the `project` in `dir` the text corrected in `avis`, the agreement on the decision `id`, then has the
  project write this agreement, on the new text, `socle` being the directory of the socle. Returns an exit code: the spec is as it was after a failure."
  [{:keys [normalln errorln]
    :as printers}
   project
   {:keys [dir socle]}
   file
   [id
    {:keys [lu corrige]
     :as avis}]]
  (let [f (str (fs/path dir file))
        ;; only a spec of the project, at its root or in `specs`
        before (when (and (seq (spec-files true file)) (fs/exists? f)) (slurp f))
        {:keys [text h already? refused]} (if before
                                            (spec-decisions/correct file before id lu corrige)
                                            {:refused "it is no spec of the project"})
        named (or (when before
                    (some #(when (= id (:id %)) (:nom %)) (spec-decisions/read-file file before)))
                  id)
        refused (or refused
                    (when text
                      (some->> (specy-refusal dir file text)
                               (str "specy refuses it: "))))]
    (cond
      refused (do (errorln project "-" named "in" (str file ", correction not written:") refused) 1)
      already? (do (normalln project "-" named "already corrected") 0)
      :else (do (spit f text)
                (let [code (try (have-written! printers
                                               project
                                               dir
                                               {:socle socle
                                                :specs {file [[id
                                                               (-> avis
                                                                   (dissoc :corrige)
                                                                   (assoc :lu h))]]}})
                                (catch Exception e (errorln (ex-message e)) 1))]
                  (if (zero? code)
                    (normalln project "-" named "corrected in" file)
                    (do
                      (spit f before)
                      (errorln project "-" named "left as it was, the agreement can't be written")))
                  code)))))

(defn- corrections-apart
  "The `write` of a project, see [[sort-out]], in two: `[corrections write]`, the corrections, `[file opinion]` each, and the rest."
  [{:keys [specs]
    :as write}]
  (let [corrected? (comp :corrige second)
        others (into (sorted-map)
                     (keep (fn [[file by-id]]
                             (when-let [by-id (seq (remove corrected? by-id))] [file (vec by-id)])))
                     specs)]
    [(for [[file by-id] specs opinion (filter corrected? by-id)] [file opinion])
     (cond-> (dissoc write :specs)
       (seq others) (assoc :specs others))]))

(defn- sort-out
  "The `opinions` on a project, as [[to-write]] gives them, apart: `:write`, for it to write, `:removals`, the lines a commit has to say
  for the removals agreed, and `:elsewhere`, the chantiers whose text was judged, not the one here. `here` is its clone,
  `others` what the other chantiers change, see [[elsewhere]], and `rules` the requirements of the socle."
  [{:keys [project propres registry]} others rules opinions]
  (let [digest (fn [reg id]
                 (registry/digest (:fingerprint (rules id)) (get (registry/entries reg) id)))
        here (into {} (map (juxt :id identity)) propres)
        spec-h (fn [clone id] (:h (first (filter #(= id (:id %)) (:propres clone)))))
        other (fn [h-of h id lu]
                (when (not= h lu)
                  (some (fn [[chantier clone]] (when (= lu (h-of clone id)) chantier))
                        (others [project id]))))
        rule-h #(digest (:registry %1) %2)
        judged (concat (for [[id {:keys [lu]} :as opinion] (:rules opinions)]
                         {:rule opinion
                          :other (other rule-h (digest registry id) id lu)})
                       (for [[file by-id] (:specs opinions)
                             [id {:keys [lu le verdict]} :as opinion] by-id
                             :let [{:keys [retrait h]} (here id)]]
                         {:spec [file opinion]
                          :removal (when (and retrait (= h lu) (= :accord verdict))
                                     (str/replace retrait "<date>" le))
                          :removed? (and retrait (= h lu))
                          :other (other spec-h h id lu)}))
        to-write (remove #(or (:other %) (:removed? %)) judged)
        specs (reduce (fn [by-file [file opinion]] (update by-file file (fnil conj []) opinion))
                      (sorted-map)
                      (keep :spec to-write))
        in-rules (vec (keep :rule to-write))]
    {:write (cond-> {}
              (seq in-rules) (assoc :rules in-rules)
              (seq specs) (assoc :specs specs))
     :removals (keep :removal judged)
     :elsewhere (distinct (keep :other judged))}))

(defn apply!
  "Has the opinions of `file`, the reviews of the page as JSON, `{:id :data}` each, written by the projects of the `chantier` of the
  monorepo in `root`, whose clones are `dirs`, `{repo dir}`, each by its own command: nothing is committed. The page has the
  opinions on every project: those on the others are only told. A text corrected in the review is written first, see [[correct!]].
  A rule of the socle is corrected in the specs of the socle only. The rules judged are those of the socle as it is in the
  chantier. Returns an exit code, a failure when an opinion could not be written."
  [{:keys [title normalln errorln]
    :as printers}
   root
   {:keys [chantier dirs]}
   file]
  (title "Opinions written in the registries and the specs")
  (let [config (propagate/read-config root)
        reviews (flatten (json/parsed-seq (java.io.StringReader. (slurp (str file))) true))
        here (into {}
                   (for [[repo dir] dirs]
                     [(project-name dir) (or (read-clone dir (arrival config repo)) {:dir dir})]))
        others (elsewhere root (reader printers config) chantier (keys dirs))
        {misplaced true
         reviews false}
        (group-by (fn [{:keys [data]}] (boolean (and (seq (:corrige data)) (nil? (:d data)))))
                  reviews)
        {given true
         absent false}
        (group-by #(contains? here (key %)) (to-write reviews))]
    (when (seq misplaced)
      (errorln "A rule is corrected in the specs of the socle, not written:"
               (str/join ", " (sort (map :id misplaced)))))
    (when absent
      (normalln "Not in the chantier, their opinions are not written:"
                (str/join ", " (sort (map key absent)))))
    (or
     (with-socle
      root
      (update-vals here :dir)
      (fn [socle-dir]
        (let [rules (registry/socle-requirements socle-dir [])
              socle (str (fs/canonicalize socle-dir))]
          (reduce (fn [code [project opinions]]
                    (let [{:keys [write removals elsewhere]}
                          (sort-out (assoc (here project) :project project) others rules opinions)
                          dir (:dir (here project))
                          [corrections write] (corrections-apart write)
                          code (reduce (fn [code [file opinion]]
                                         (max code
                                              (correct! printers
                                                        project
                                                        {:dir dir
                                                         :socle socle}
                                                        file
                                                        opinion)))
                                       code
                                       corrections)]
                      (when (seq elsewhere)
                        (normalln project
                                  "- judged on the text of another chantier, left to it:"
                                  (str/join ", " elsewhere)))
                      (when (seq removals)
                        (normalln project "- removals agreed, the message of the commit says:")
                        (run! normalln removals))
                      (if (empty? write)
                        code
                        (max code
                             (have-written! printers project dir (assoc write :socle socle))))))
                  (if (seq misplaced) 1 0)
                  (sort-by key given)))))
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
  "`bb decisions [<file>]` writes the decisions published, the ones of the projects themselves in [[own-file]] beside them, and what each
  chantier open changes. In a
  `chantier`, `{:chantier :dir :dirs}`, its clones being `dirs`, `{repo dir}`, it writes what they change, in its directory `:dir`, and
  `bb decisions --apply <file>` writes back the opinions. Returns an exit code."
  ([printers root args] (run printers root args {}))
  ([{:keys [errorln normalln]
     :as printers}
    root
    args
    {:keys [dir]
     :as chantier}]
   (let [{:keys [error file]
          reviews :apply}
         (parse-args args)
         ;; the one of the chantier, where the command is run
         at #(str (fs/path (or dir root) %))
         error (cond
                 error error
                 (and reviews file) (str "Unexpected " file)
                 (and reviews (not dir))
                 "Opinions are written in a chantier, that has the projects judged"
                 (and reviews (not (fs/exists? (at reviews)))) (str "No file " (at reviews)))]
     (cond
       error (do (errorln error) (normalln "Usage:" usage) 1)
       reviews (apply! printers root chantier (at reviews))
       :else (write! printers root chantier (at (or file default-file)))))))
