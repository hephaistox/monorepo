(ns tasks.chantier-open
  "Opens a chantier, and adds projects to it: `bb chantier open` and `bb chantier add`.

  A chantier has its own directory, `chantiers/<name>`, ignored by git: a clone of each of its projects, all on the branch
  `<name>`, the `chantier.edn` that declares them (`auto-build.project.chantier`), and a `CLAUDE.md` telling what it is for.
  The same project can be in several chantiers, each with its clone and its branch.

  A chantier is opened for issues. GitHub links a branch to an issue only when it creates the branch, and to only one: the branch is
  created there first, then cloned.

  Everything is checked before anything is created, and what was created is taken back when the rest fails."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [auto-build.tasks.issues     :as build-issues]
   [auto-build.tasks.ship       :as ship]
   [babashka.fs                 :as fs]
   [cheshire.core               :as json]
   [clojure.edn                 :as edn]
   [clojure.string              :as str]
   [tasks.clones                :as clones]
   [tasks.issues                :as issues]
   [tasks.progress              :as progress]
   [tasks.projects              :as projects]
   [tasks.propagate             :as propagate]
   [tasks.secrets               :as secrets]))

(defn- fail! [& texts] (throw (ex-info (str/join " " texts) {::refused true})))

;; ********************************************************************************
;; *** What is asked
;; ********************************************************************************

(defn parse-args
  "`{:chantier :projects :issues :alone?}` from `<name> <project>... --issue <issue> [--alone]`, `--issue` being given for each
  issue, and the options anywhere."
  [args]
  (loop [[a b & more :as args] args
         words []
         issues []
         alone? false]
    (cond
      (empty? args) {:chantier (first words)
                     :projects (vec (distinct (rest words)))
                     :issues (vec (distinct issues))
                     :alone? alone?}
      (= "--alone" a) (recur (rest args) words issues true)
      (#{"--issue" "-i"} a) (recur more
                                   words
                                   (cond-> issues
                                     b (conj b))
                                   alone?)
      :else (recur (rest args) (conj words a) issues alone?))))

(defn name-refusal
  "Why `chantier` can't name a chantier, `nil` when it can: it is a directory, and a branch, as
  `auto-build.project.chantier` reads it."
  [chantier]
  (cond
    (str/blank? chantier) "a name is expected"
    (str/includes? chantier "/") "its name is a directory, without `/`"
    (or (not (re-matches #"[\p{L}\p{N}_][\p{L}\p{N}._-]*" chantier))
        (re-find #"\.\.|\.$|\.lock$" chantier))
    (str "`" chantier "` is not the name of a branch: letters, digits, `.`, `_` and `-` only")))

(defn- project-of
  "The project of `repos` called `word`, by its directory or its repository; `nil` when there is none."
  [repos word]
  (first (filter #(or (= word %) (= word (clones/repository-name %))) repos)))

;; ********************************************************************************
;; *** GitHub
;; ********************************************************************************

(defn- graphql
  "What GitHub answers to `query`, its `variables` being `name=value`. Throws when it refuses."
  [dir query & variables]
  (let [{:keys [ok? out err]} (apply ship/gh
                                     dir
                                     "api"
                                     "graphql"
                                     "-f"
                                     (str "query=" query)
                                     (mapcat (partial vector "-f") variables))]
    (when-not ok? (fail! "GitHub refuses:" err))
    (:data (json/parse-string out true))))

(defn- ask-issue
  "The issue `[owner repository number]`: `{:id :title :url :state}`, `nil` when there is none. An unknown one is an error for
  GitHub, like a repository without access."
  [root [owner repository number]]
  (let
    [{:keys [ok? out err]}
     (ship/gh
      root
      "api" "graphql"
      "-f"
      "query=query($owner:String!,$name:String!,$number:Int!){repository(owner:$owner,name:$name){issue(number:$number){id title url state}}}"
      "-f" (str "owner=" owner)
      "-f" (str "name=" repository)
      "-F" (str "number=" number))]
    (cond
      ok? (get-in (json/parse-string out true) [:data :repository :issue])
      (str/includes? err "Could not resolve") nil
      :else (fail! "GitHub refuses:" err))))

(defn- create-linked!
  "Creates on GitHub the `branch` of the `repository`, at the commit `sha`, linked to the issue of this `issue-id`. Is it
  done? GitHub answers nothing when the branch was already there."
  [root {:keys [repository branch sha issue-id]}]
  (let [id (get-in (graphql
                    root
                    "query($owner:String!,$name:String!){repository(owner:$owner,name:$name){id}}"
                    (str "owner=" clones/organization)
                    (str "name=" repository))
                   [:repository :id])]
    (some?
     (get-in
      (graphql
       root
       "mutation($issue:ID!,$sha:GitObjectID!,$branch:String!,$repository:ID!){createLinkedBranch(input:{issueId:$issue,oid:$sha,name:$branch,repositoryId:$repository}){linkedBranch{id}}}"
       (str "issue=" issue-id)
       (str "sha=" sha)
       (str "branch=" branch)
       (str "repository=" id))
      [:createLinkedBranch :linkedBranch]))))

(defn- start!
  "Gives the `issues`, `[owner repository number]`, the label and the status of an issue under way."
  [printers root issues]
  (build-issues/update! printers
                        (partial ship/gh root)
                        (into {} (map #(vector % :started)) issues)))

(def github
  "What is known of GitHub: the address of a repository, and what is asked through its API, each taking the root of the
  monorepo."
  {:address clones/address
   :ask-issue ask-issue
   :create-linked! create-linked!
   :start! start!
   :mark! issues/mark!})

;; ********************************************************************************
;; *** The clones
;; ********************************************************************************

(defn- git!
  "What `git` answers to `args` in `dir`; refuses the chantier when it fails."
  [dir & args]
  (let [{:keys [ok? out err]} (apply ship/sh dir "git" args)]
    (when-not ok? (fail! "git" (str/join " " args) "-" err))
    out))

(defn- remote-heads
  "The branches of the repository at `url`, `{name sha}`."
  [root url]
  (into {}
        (for [line (str/split-lines (git! root "ls-remote" "--heads" url))
              :let [[sha head] (str/split line #"\s+" 2)]
              :when head]
          [(str/replace-first head "refs/heads/" "") sha])))

(defn- clone!
  "Clones in `dir` the project at `url`, on its `branch`."
  [root {:keys [url branch]} dir]
  (git! root "clone" "-q" "--branch" branch url (str dir)))

;; ********************************************************************************
;; *** Its files
;; ********************************************************************************

(defn declaration
  "The content of `chantier.edn`, `content` with the projects of `repos` and the `branch` added."
  [content repos branch]
  (reduce (fn [content repo]
            (if (= progress/socle repo)
              (assoc content :socle repo)
              (assoc-in content
               [:projects
                (symbol (str "com.github." clones/organization) (clones/repository-name repo))]
               repo)))
          (assoc content :branch branch)
          repos))

(defn- declaration-text
  [{:keys [projects socle branch]}]
  (str ";; Les projets de ce chantier, écrit par `bb chantier open` et `bb chantier add`.\n"
       "{:branch "
       (pr-str branch)
       (when socle (str "\n :socle " (pr-str socle)))
       (when (seq projects)
         (str "\n :projects {"
              (str/join "\n            "
                        (for [[lib dir] (sort projects)] (str lib " " (pr-str dir))))
              "}"))
       "}\n"))

(def commands
  "The commands on a chantier run from its directory, and what each does."
  {"add" "Add a project: bb add <project>... [--issue <repository>#<number>] [--alone]"
   "bp" "Run bb bp in every project, or those of --only"
   "close" "Delete this chantier, once nothing would be lost"
   "decisions"
   "Write what the chantier changes in the specs, to review it; --apply <file> writes the opinions"
   "deps-check" "Run bb deps-check in every project, or those of --only"
   "la" "Show what each project would deliver; --go delivers them"
   "lint" "Run bb lint in every project, or those of --only"
   "prod" "Show what production would get; --go puts it there"
   "propagate" "Not for a chantier: tells what to run instead"
   "status" "Tell what is not committed, and the pins that are not the commits here"
   "test" "Run bb test in every project, or those of --only"})

(defn tasks-text
  "The `bb.edn` of the `chantier`: each of the [[commands]] runs the one of the monorepo, two directories above, on this chantier."
  [chantier]
  (str
   ";; Écrit par `bb chantier open` : chaque commande lance celle du monorepo sur ce chantier.\n"
   "{:tasks\n {"
   (str/join "\n  "
             (for [[command doc] (sort commands)]
               (str command
                    "\n  {:doc "
                    (pr-str doc)
                    "\n   :task (apply shell {:dir \"../..\"} \"bb\" \"chantier\" "
                    (pr-str command)
                    " "
                    (pr-str chantier)
                    " *command-line-args*)}")))
   "}}\n"))

(defn- project-line [repo] (str "- `" repo "`"))

(defn- issue-line
  [{:keys [title url]
    [_ repository number] :issue}]
  (str "- [" repository "#" number "](" url ") " title))

(defn instructions
  "The `CLAUDE.md` of the `chantier`: its projects and its issues, where its aim, its limits and its decisions are, for all to read,
  and kept once it is closed. In french, like the one of the monorepo, that Claude reads too."
  [chantier repos issues]
  (str
   "# Chantier "
   chantier
   "\n\nLes règles communes sont dans le `CLAUDE.md` du monorepo, deux dossiers plus haut. "
   "Travailler seulement dans les clones de ce dossier, sur la branche `"
   chantier
   "`. D'ici, `bb status`, `bb test`, `bb la`… portent sur tout le chantier : `bb tasks` les donne."
   "\n\nLe but, les limites et les décisions sont dans les issues ci-dessous : les lire avant de commencer "
   "(`gh issue view <numéro> -R hephaistox/<dépôt> --comments`), et y écrire ce qui change, pas ici."
   "\n\n## Issues\n\n"
   (str/join "\n" (map issue-line issues))
   "\n\n## Projets\n\n"
   (str/join "\n" (map project-line repos))
   "\n"))

(defn clojure-text
  "The command `clojure` of the chantiers of the monorepo in `root`, for the editors: see [[tasks.chantier-clojure]]."
  [root]
  (str
   "#!/usr/bin/env bash\n"
   "# Écrit par `bb chantier open` : clojure, avec les clones du chantier à la place des versions épinglées.\n"
   "exec bb --config '"
   (str/replace (str (fs/path root "bb.edn")) "'" "'\\''")
   "' -m tasks.chantier-clojure \"$@\"\n"))

(def emacs-file
  "The settings of Emacs in a clone, read after the `.dir-locals.el` of the project."
  ".dir-locals-2.el")

(defn- set-editor!
  "Has the REPL started by CIDER in the `clone` of the chantier in `dir` take the other clones. git does not see it, and a file the
  project has is left."
  [root dir clone]
  (let [command (fs/path dir "clojure")
        settings (fs/path clone emacs-file)]
    (when-not (fs/exists? command)
      (spit (str command) (clojure-text root))
      (fs/set-posix-file-permissions command "rwxr-xr-x"))
    (when-not (fs/exists? settings)
      (when-not (:ok? (ship/sh (str clone) "git" "check-ignore" "-q" "--" emacs-file))
        (let [exclude (fs/path clone ".git" "info" "exclude")]
          (fs/create-dirs (fs/parent exclude))
          (spit (str exclude) (str "\n" emacs-file "\n") :append true)))
      (spit (str settings)
            (str ";; Écrit par `bb chantier open`\n((nil . ((cider-clojure-cli-command . "
                 (pr-str (str command))
                 "))))\n")))))

(defn add-lines
  "The `text` of a `CLAUDE.md` with `lines` at the end of its `section`, those already there left out. A section that was removed is
  written again at the end."
  [text section lines]
  (let [all (str/split-lines text)
        heading (str "## " section)
        new-lines (remove (set all) lines)
        [before [_ & after]] (split-with #(not= heading %) all)
        [content following] (split-with #(not (str/starts-with? % "## ")) after)
        content (->> content
                     reverse
                     (drop-while str/blank?)
                     reverse)]
    (if (empty? new-lines)
      text
      (str (str/trim (str/join "\n"
                               (concat before
                                       (when-not (some #{heading} all) [""])
                                       [heading]
                                       (if (seq content) content [""])
                                       new-lines
                                       (when (seq following) (cons "" following)))))
           "\n"))))

;; ********************************************************************************
;; *** Open, add
;; ********************************************************************************

(defn- chosen-projects
  "The projects called `words`, all known, see [[tasks.projects/all]]."
  [config words]
  (let [repos (projects/all config)
        unknown (remove (partial project-of repos) words)]
    (when (seq unknown)
      (fail! "Unknown:" (str/join ", " unknown) "- choose among" (str/join ", " (sort repos))))
    (when (empty? words) (fail! "Which projects? Choose among" (str/join ", " (sort repos))))
    (vec (distinct (map (partial project-of repos) words)))))

(defn- with-dependents
  "`repos`, and those depending on the ones `:shared` in `config`, unless `alone?`; those `there` already are left out."
  [{:keys [normalln]
    :as printers}
   root
   config
   repos
   alone?
   there]
  (let [shared (filter (set (:shared config)) repos)]
    (if (or alone? (empty? shared))
      repos
      (let [{dependents :repos
             :keys [unread]}
            (propagate/dependents printers root config (projects/all config) progress/socle shared)
            added (sort (remove (into (set repos) there) dependents))]
        (when (seq unread)
          (fail! "Not read on GitHub, they may depend on it:"
                 (str/join ", " unread)
                 "- try again, or take the projects named only, by `--alone`"))
        (when (seq added)
          (normalln "Depending on"
                    (str (str/join ", " shared) ", added too:")
                    (str/join ", " added)
                    "- `--alone` leaves them out"))
        (into (vec repos) added)))))

(defn- read-issues
  "The issues `texts` name, `[{:issue :id :title :url}]`, all of them open."
  [{:keys [ask-issue]} root texts]
  (when (empty? texts)
    (fail! "For which issues? A chantier has at least one: `--issue auto-sim#12`"))
  (vec (for [text texts
             :let [issue (or (issues/parse-issue text)
                             (fail! "Not an issue:" text "- `auto-sim#12`"))
                   {:keys [state]
                    :as found}
                   (ask-issue root issue)]]
         (cond
           (nil? found) (fail! "No such issue:" text)
           (not= "OPEN" state) (fail! "Closed:" (:url found))
           :else (assoc found :issue issue)))))

(defn- to-create
  "What is needed to create the `branch` of the project `repo`, and to clone it, its issue being the first of `issues` of its
  own, else the first of all. Refuses when GitHub already has this branch."
  [{:keys [address]} root config branch issues repo]
  (let [url (address (clones/repository-name repo))
        heads (remote-heads root url)
        target (propagate/target-branch config repo)
        own (first (filter #(= (clones/repository-name repo) (second (:issue %))) issues))]
    (when (heads branch)
      (fail! "The branch" (str "`" branch "`")
             "is already on GitHub, in" (clones/repository-name repo)))
    {:repo repo
     :repository (clones/repository-name repo)
     :url url
     :branch branch
     :sha (or (heads target) (fail! repo "has no branch" target))
     :issue-id (:id (or own (first issues)))}))

(defn- take-back!
  "Deletes what was created before a failure: the branches `created` on GitHub, still on the commit they were created at, and
  the directories `dirs`. Returns what could not be."
  [root created dirs]
  (doseq [dir dirs] (fs/delete-tree dir {:force true}))
  (doall (for [{:keys [url branch sha repository]} created
               :let [{:keys [ok?]} (ship/sh root
                                            "git"
                                            "push"
                                            "-q"
                                            (str "--force-with-lease=refs/heads/" branch ":" sha)
                                            url
                                            (str ":refs/heads/" branch))]
               :when (not ok?)]
           (str repository " " branch))))

(defn- create-all!
  "Creates the branch of each of `wanted` then its clone in `dir`, and runs `write!`. When something fails, all of it is
  taken back, and `new-dirs` deleted."
  [{:keys [normalln errorln]
    :as printers}
   {:keys [create-linked!]}
   root
   dir
   wanted
   new-dirs
   write!]
  (let [created (atom [])]
    (try (doseq [{:keys [repo branch repository]
                  :as project}
                 wanted]
           (when-not (create-linked! root project)
             (fail! "GitHub did not create the branch" branch "of" repository))
           (swap! created conj project)
           (clone! root project (fs/path dir repo))
           (normalln repo "- cloned, on" branch)
           (secrets/link! printers root repo (fs/path dir repo))
           (set-editor! root dir (fs/path dir repo)))
         (write!)
         (catch Exception e
           (when-let [left (seq (take-back! root @created new-dirs))]
             (errorln "To delete by hand on GitHub:" (str/join ", " left)))
           (throw e)))))

(defn- open!
  [{:keys [normalln uri-str]
    :as printers}
   github
   root
   {:keys [chantier projects issues alone?]}]
  (let [config (propagate/read-config root)
        dir (fs/path root clones/directory chantier)
        _ (when-let [why (name-refusal chantier)] (fail! why))
        _ (when (fs/exists? dir) (fail! "There is already a chantier" (str "`" chantier "`")))
        repos (chosen-projects config projects)
        issues (read-issues github root issues)
        repos (with-dependents printers root config repos alone? #{})
        wanted (mapv (partial to-create github root config chantier issues) repos)]
    (fs/create-dirs dir)
    (create-all! printers
                 github
                 root
                 dir
                 wanted
                 [dir]
                 #(do (spit (str (fs/path dir build-chantier/filename))
                            (declaration-text (declaration {} repos chantier)))
                      (spit (str (fs/path dir "bb.edn")) (tasks-text chantier))
                      (spit (str (fs/path dir "CLAUDE.md")) (instructions chantier repos issues))
                      (build-chantier/read-file (str (fs/path dir build-chantier/filename)))))
    ;; first: it puts them in the project of GitHub, and only an issue there has a status
    ((:mark! github) printers root (into {} (map (fn [{:keys [issue]}] [issue chantier])) issues))
    ((:start! github) printers root (map :issue issues))
    (normalln "Open. Its aim and its limits are to be written in its issues:"
              (str/join ", " (map (comp uri-str :url) issues)))
    (normalln "Then start Claude there:" (uri-str (str "cd " dir " && claude")))))

(defn- add!
  [{:keys [normalln]
    :as printers}
   github
   root
   {:keys [chantier projects issues alone?]}]
  (let [config (propagate/read-config root)
        dir (fs/path root clones/directory (str chantier))
        file (fs/path dir build-chantier/filename)
        notes (fs/path dir "CLAUDE.md")
        _ (when (or (name-refusal chantier) (not (fs/exists? file)))
            (fail! "No chantier" (str "`" chantier "`") "is open"))
        content (edn/read-string (slurp (str file)))
        text (if (fs/exists? notes) (slurp (str notes)) "")
        repos (chosen-projects config projects)
        there (set (cons (:socle content) (vals (:projects content))))
        _ (when-let [twice (seq (filter #(or (there %) (fs/exists? (fs/path dir %))) repos))]
            (fail! "Already in the chantier:" (str/join ", " twice)))
        repos (with-dependents printers root config repos alone? there)
        new-issues (if (seq issues) (read-issues github root issues) [])
        ;; the first of the chantier is the one of a project without any
        known (when-not (every? (fn [repo]
                                  (some #(= (clones/repository-name repo) (second (:issue %)))
                                        new-issues))
                                repos)
                (let [written (issues/written-issues text)]
                  (when (or (seq written) (empty? new-issues)) (read-issues github root written))))
        all (into (vec known) new-issues)
        wanted (mapv (partial to-create github root config (or (:branch content) chantier) all)
                     repos)
        former (slurp (str file))]
    (try (create-all! printers
                      github
                      root
                      dir
                      wanted
                      (map (partial fs/path dir) repos)
                      #(do (spit (str file)
                                 (declaration-text
                                  (declaration content repos (or (:branch content) chantier))))
                           (build-chantier/read-file (str file))
                           (spit (str notes)
                                 (-> text
                                     (add-lines "Issues" (map issue-line new-issues))
                                     (add-lines "Projets" (map project-line repos))))))
         (catch Exception e (spit (str file) former) (throw e)))
    ;; first: it puts them in the project of GitHub, and only an issue there has a status
    ((:mark! github) printers root (into {} (map (fn [{:keys [issue]}] [issue chantier])) all))
    ((:start! github) printers root (map :issue all))
    (normalln "Added to" (str "`" chantier "`:") (str/join ", " repos))))

(def usage
  "How each command is written."
  {"open" "bb chantier open <name> <project>... --issue <repository>#<number> [--alone]"
   "add" "bb chantier add <name> <project>... [--issue <repository>#<number>] [--alone]"})

(defn run
  "Runs `command`, `open` or `add`, with `args` in the monorepo `root`. What is asked to GitHub is in `github`. Returns an
  exit code: when it is not 0, the computer and GitHub are as they were."
  ([printers root command args] (run printers root command args github))
  ([{:keys [title errorln]
     :as printers}
    root
    command
    args
    github]
   (title "Chantier:" command (first args))
   (try (({"open" open!
           "add" add!}
          command)
         printers
         github
         (str (fs/canonicalize root))
         (parse-args args))
        0
        (catch Exception e
          (errorln (ex-message e))
          (if (::refused (ex-data e)) (errorln "Nothing is changed -" (usage command)) (throw e))
          1))))
