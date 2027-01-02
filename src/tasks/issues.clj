(ns tasks.issues
  "Shows on GitHub which issues are started or done, for every project, from the commits of the chantiers not delivered
  yet: `bb la` does it for the work it delivers, but a work kept on the computer is not seen before. Nothing is cloned.

  Every open issue is in one project of the organization, [[board]], its [[chantier-field]] telling which chantier treats it: the
  missing ones are added. It runs here and not on GitHub: the automatic addition of its projects
  takes one repository each, set by hand, and a workflow would need one more token, opening the projects of the
  organization."
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
   [cheshire.core           :as json]
   [clojure.string          :as str]
   [tasks.clones            :as clones]
   [tasks.projects          :as projects]
   [tasks.propagate         :as propagate]))

(defn projects
  "Every project, the monorepo included, as `[repo branch]`, the branch being the one its work arrives on, from the `config`
  of `bb propagate`."
  [config]
  (vec (for [repo (projects/all config)] [repo (propagate/target-branch config repo)])))

(def board "The title of the project of GitHub where every open issue is." "Toutes les issues")

(def chantier-field
  "The field of the [[board]] telling which chantier an issue is treated in, or was: a text, since the values of a list are
  written again all together at each change."
  "Chantier")

(defn parse-issue
  "The issue `text` names, `[owner repository number]`: `auto-sim#12`, `hephaistox/auto-sim#12`, or its address on GitHub.
  `nil` when it names none."
  [text]
  (when-let [[_ owner repository number]
             (or (re-matches #"https://github\.com/([\w.-]+)/([\w.-]+)/issues/(\d+)(?:[#?].*)?"
                             (str text))
                 (re-matches #"(?:([\w.-]+)/)?([\w.-]+)#(\d+)" (str text)))]
    [(or owner clones/organization) repository (parse-long number)]))

(defn written-issues
  "The issues the section of a `CLAUDE.md` of this `text` holds, in their order, the texts [[parse-issue]] reads."
  [text]
  (->> (str/split-lines text)
       (drop-while #(not= "## Issues" %))
       rest
       (take-while #(not (str/starts-with? % "## ")))
       (keep #(second (re-find #"\]\((https://github\.com/[^)]+/issues/\d+)\)" %)))))

(defn missing
  "Those of `issues`, as [[open-issues]] tells them, that are not in the project `board-id`."
  [board-id issues]
  (remove (fn [{:keys [projectItems]}]
            (some #(= board-id (get-in % [:project :id])) (:nodes projectItems)))
          issues))

(defn- graphql
  "What GitHub answers to `query`, its `variables` given as `name=value`: texts, but for the number
  of an issue. Throws when it refuses."
  [dir query & variables]
  (let [{:keys [ok? out err]}
        (apply ship/gh
               dir
               "api"
               "graphql"
               "-f"
               (str "query=" query)
               (mapcat #(vector (if (str/starts-with? % "number=") "-F" "-f") %) variables))]
    (when-not ok? (throw (ex-info err {})))
    (:data (json/parse-string out true))))

(defn- open-issues
  "The open issues of the project `repo`, with the projects of GitHub each is in."
  [root repo]
  (loop [after nil
         found []]
    (let
      [{:keys [nodes pageInfo]}
       (get-in
        (apply
         graphql
         root
         "query($owner:String!,$name:String!,$after:String){repository(owner:$owner,name:$name){issues(states:OPEN,first:100,after:$after){pageInfo{hasNextPage endCursor} nodes{id url projectItems(first:20){nodes{project{id}}}}}}}"
         (str "owner=" clones/organization)
         (str "name=" (clones/repository-name repo))
         (when after [(str "after=" after)]))
        [:repository :issues])
       found (into found nodes)]
      (if (:hasNextPage pageInfo) (recur (:endCursor pageInfo) found) found))))

(defn- find-board
  "The project [[board]] of the organization: its `:id`, and that of its [[chantier-field]], `:chantier`, `nil` without one. `nil`
  without such a project."
  [root]
  (when-let
    [{:keys [id fields]}
     (->>
       (graphql
        root
        "query($owner:String!){organization(login:$owner){projectsV2(first:100){nodes{id title closed fields(first:50){nodes{...on ProjectV2Field{id name}}}}}}}"
        (str "owner=" clones/organization))
       :organization
       :projectsV2
       :nodes
       (filter #(and (= board (:title %)) (not (:closed %))))
       first)]
    {:id id
     :chantier (:id (first (filter #(= chantier-field (:name %)) (:nodes fields))))}))

(defn- add!
  "Adds the `issue` to the project `id`. GitHub adds the sub-issues of an issue by itself: one there meanwhile is no failure."
  [dir id issue]
  (try
    (graphql
     dir
     "mutation($project:ID!,$issue:ID!){addProjectV2ItemById(input:{projectId:$project,contentId:$issue}){item{id}}}"
     (str "project=" id)
     (str "issue=" issue))
    (catch clojure.lang.ExceptionInfo e
      (when-not (str/includes? (str (ex-message e)) "already exists") (throw e)))))

(defn- item-in
  "The item of the issue `[owner repository number]` in the project `id`: `{:issue :item :chantier}`, `:item` being `nil` when it is
  not there; `nil` without such an issue."
  [root id [owner repository number]]
  (let
    [{:keys [projectItems]
      issue :id}
     (get-in
      (graphql
       root
       "query($owner:String!,$name:String!,$number:Int!){repository(owner:$owner,name:$name){issue(number:$number){id projectItems(first:20){nodes{id project{id} fieldValueByName(name:\"Chantier\"){...on ProjectV2ItemFieldTextValue{text}}}}}}}"
       (str "owner=" owner)
       (str "name=" repository)
       (str "number=" number))
      [:repository :issue])
     here (first (filter #(= id (get-in % [:project :id])) (:nodes projectItems)))]
    (when issue
      {:issue issue
       :item (:id here)
       :chantier (get-in here [:fieldValueByName :text])})))

(defn- create-field!
  "Adds the [[chantier-field]] to the project `id`. Returns its id."
  [root id]
  (get-in
   (graphql
    root
    "mutation($project:ID!,$name:String!){createProjectV2Field(input:{projectId:$project,dataType:TEXT,name:$name}){projectV2Field{...on ProjectV2Field{id}}}}"
    (str "project=" id)
    (str "name=" chantier-field))
   [:createProjectV2Field :projectV2Field :id]))

(defn mark!
  "Gives each of the issues of `chantiers`, `{[owner repository number] chantier}`, the name of its chantier in the
  [[chantier-field]]. What GitHub refuses is told, and stops nothing. Is all done?"
  [{:keys [normalln errorln]} root chantiers]
  (try
    (when-let [{:keys [id]
                field-id :chantier}
               (when (seq chantiers) (find-board root))]
      (let [field-id (or field-id (create-field! root id))]
        (doseq [[[owner repository number :as issue] chantier] (sort chantiers)
                :let [found (item-in root id issue)]
                :when (and found (not= chantier (:chantier found)))]
          (when-not (:item found) (add! root id (:issue found)))
          (graphql
           root
           "mutation($project:ID!,$item:ID!,$field:ID!,$text:String!){updateProjectV2ItemFieldValue(input:{projectId:$project,itemId:$item,fieldId:$field,value:{text:$text}}){projectV2Item{id}}}"
           (str "project=" id)
           (str "item=" (or (:item found) (:item (item-in root id issue))))
           (str "field=" field-id)
           (str "text=" chantier))
          (normalln "Issue" (str "https://github.com/" owner "/" repository "/issues/" number)
                    "- chantier" chantier))))
    true
    (catch clojure.lang.ExceptionInfo e
      (errorln "The chantier is not told on its issues:" (ex-message e))
      false)))

(defn- opened-for
  "The issues each chantier open in `root` is for, as written in its `CLAUDE.md`: `{issue chantier}`."
  [root]
  (let [dir (fs/path root clones/directory)]
    (into {}
          (for [chantier (when (fs/exists? dir) (sort (fs/list-dir dir)))
                :let [notes (fs/path chantier "CLAUDE.md")]
                :when (fs/exists? notes)
                text (written-issues (slurp (str notes)))]
            [(parse-issue text) (str (fs/file-name chantier))]))))

(defn- add-missing!
  "Puts each open issue of the project `repo` in the [[board]], of this `id`."
  [{:keys [normalln]} root repo id]
  (doseq [{:keys [url]
           issue :id}
          (missing id (open-issues root repo))]
    (add! root id issue)
    (normalln "Issue" url "- added to" board)))

(defn- on-github
  "`git` in the project `repo` as it is on GitHub, without a clone: its address, and no commit to deliver."
  [repo & [command]]
  {:ok? true
   :out (if (= "remote" command) (clones/address (clones/repository-name repo)) "")})

(defn run
  "Updates the issues of each project, one after the other: GitHub slows down who writes too fast. Their commits to deliver are
  those of the chantiers open in `root`, see [[tasks.clones/works]], whose name is given to their issues; those written in the
  `CLAUDE.md` of a chantier are started too, cited or not. Returns an exit code, a failure
  when the issues can't be added, or their chantier told."
  [{:keys [title normalln errorln]
    :as printers}
   root]
  (let [all (projects (propagate/read-config root))
        works (group-by :repo (clones/works root))
        gh (partial ship/gh root)
        added (do (title "Issues to add to the project" board)
                  (try (if-let [found (find-board root)]
                         (run! (fn [[repo]] (add-missing! printers root repo (:id found))) all)
                         (normalln "No project named" board "- nothing is added"))
                       0
                       (catch clojure.lang.ExceptionInfo e
                         (errorln "The issues are not added:" (ex-message e))
                         1)))]
    ;; after: the status of those just added is set too
    (title "Issues started, and done but not delivered")
    (let [cited (doall
                 (for [[repo branch] all
                       :let [base (str "origin/" branch)
                             _ (build-issues/refresh! printers gh (partial on-github repo) base)]
                       {:keys [dir chantier]} (works repo)
                       :let [git (partial ship/sh dir "git")
                             _ (git "fetch" "-q" "origin")
                             issues (build-issues/work git (str base "..HEAD"))]]
                   (do (build-issues/update! printers gh issues)
                       (when chantier
                         (into {} (map (fn [issue] [issue chantier])) (keys issues))))))
          opened (opened-for root)]
      (build-issues/update!
       printers
       gh
       (into {} (map #(vector % :started)) (keys (apply dissoc opened (mapcat keys cited)))))
      (if (mark! printers root (into opened cited)) added 1))))
