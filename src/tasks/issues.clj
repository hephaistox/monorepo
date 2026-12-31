(ns tasks.issues
  "Shows on GitHub which issues are started or done, for every project here, from the commits not delivered yet: `bb la`
  does it for the work it delivers, but a work kept on the computer is not seen before.

  Every open issue is in one project of the organization, [[board]], its field [[field]] telling which work it belongs to:
  the missing ones are added, to be sorted by hand. It runs here and not on GitHub: the automatic addition of its projects
  takes one repository each, set by hand, and a workflow would need one more token, opening the projects of the
  organization."
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
   [cheshire.core           :as json]
   [clojure.string          :as str]
   [tasks.progress          :as progress]
   [tasks.propagate         :as propagate]))

(defn projects
  "The projects cloned in `root`, itself included, as `[dir branch]`, the branch being the one their work arrives on, from the
  `config` of `bb propagate`."
  [root config]
  (conj (vec (for [repo (conj (vec (:projects config)) progress/socle)
                   :let [dir (str (fs/path root repo))]
                   :when (fs/exists? (fs/path dir ".git"))]
               [dir (propagate/target-branch config repo)]))
        [(str root) "main"]))

(def board "The title of the project of GitHub where every open issue is." "Toutes les issues")

(def field "The field of the [[board]] telling which work an issue belongs to." "Projet")

(def triage "The value of the [[field]] of the issues nobody has sorted yet." "À trier")

(defn to-triage
  "What to do for each issue of `issues`, as [[open-issues]] tells it, to be in the project `board-id` with a value of its
  [[field]]: `{:add [issue] :sort [issue]}`, `:item` being the one of an issue there without a value. One already sorted is
  left as it is."
  [board-id issues]
  (reduce (fn [todo
               {:keys [projectItems]
                :as issue}]
            (let [here (first (filter #(= board-id (get-in % [:project :id]))
                                      (:nodes projectItems)))]
              (cond
                (nil? here) (update todo :add conj issue)
                (nil? (get-in here [:fieldValueByName :name]))
                (update todo :sort conj (assoc issue :item (:id here)))
                :else todo)))
          {:add []
           :sort []}
          issues))

(defn- graphql
  "What GitHub answers to `query`, its `variables` given as `name=value`; `gh` fills in `{owner}` and `{repo}`, those of `dir`.
  Throws when it refuses."
  [dir query & variables]
  (let [{:keys [ok? out err]} (apply ship/gh
                                     dir
                                     "api"
                                     "graphql"
                                     "-f"
                                     (str "query=" query)
                                     (mapcat (partial vector "-F") variables))]
    (when-not ok? (throw (ex-info err {})))
    (:data (json/parse-string out true))))

(defn- open-issues
  "The open issues of the project in `dir`, with the projects each is in."
  [dir]
  (loop [after nil
         found []]
    (let
      [{:keys [nodes pageInfo]}
       (get-in
        (apply
         graphql
         dir
         "query($owner:String!,$name:String!,$after:String){repository(owner:$owner,name:$name){issues(states:OPEN,first:100,after:$after){pageInfo{hasNextPage endCursor} nodes{id url projectItems(first:20){nodes{id project{id} fieldValueByName(name:\"Projet\"){...on ProjectV2ItemFieldSingleSelectValue{name}}}}}}}}"
         "owner={owner}"
         "name={repo}" (when after [(str "after=" after)]))
        [:repository :issues])
       found (into found nodes)]
      (if (:hasNextPage pageInfo) (recur (:endCursor pageInfo) found) found))))

(defn- find-board
  "The project [[board]] of the organization of the project in `dir`: its `:id`, that of its [[field]], `:field`, and that of
  the value [[triage]], `:option`. `nil` without such a project, throws when it lacks one of them."
  [dir]
  (when-let
    [{:keys [id]
      :as found}
     (->>
       (graphql
        dir
        "query($owner:String!){organization(login:$owner){projectsV2(first:100){nodes{id title closed fields(first:50){nodes{...on ProjectV2SingleSelectField{id name options{id name}}}}}}}}"
        "owner={owner}")
       :organization
       :projectsV2
       :nodes
       (filter #(and (= board (:title %)) (not (:closed %))))
       first)]
    (let [;; asked by its name, GitHub refuses the whole question when one project lacks it
          {:keys [options]
           field-id :id}
          (first (filter #(= field (:name %)) (get-in found [:fields :nodes])))
          option (first (filter #(= triage (:name %)) options))]
      (when-not option
        (throw (ex-info (str "the project " board " has no field " field " with the value " triage)
                        {})))
      {:id id
       :field field-id
       :option (:id option)})))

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

(defn- sort-out!
  "Puts each open issue of the project in `dir` in the [[board]], with the value [[triage]] for those without one."
  [{:keys [normalln]}
   dir
   {:keys [id option]
    field-id :field}]
  (let [issues (open-issues dir)
        {:keys [add]} (to-triage id issues)]
    (doseq [issue add] (add! dir id (:id issue)))
    ;; read again: the items just added, by us or by GitHub, have no value yet
    (doseq [{:keys [url item]} (:sort (to-triage id (if (seq add) (open-issues dir) issues)))]
      (graphql
       dir
       "mutation($project:ID!,$item:ID!,$field:ID!,$option:String!){updateProjectV2ItemFieldValue(input:{projectId:$project,itemId:$item,fieldId:$field,value:{singleSelectOptionId:$option}}){projectV2Item{id}}}"
       (str "project=" id)
       (str "item=" item)
       (str "field=" field-id)
       (str "option=" option))
      (normalln "Issue" url "- to sort"))))

(defn run
  "Updates the issues of each project in `root`, one after the other: GitHub slows down who writes too fast. Returns an exit
  code, a failure when the issues can't be sorted."
  [{:keys [title normalln errorln]
    :as printers}
   root]
  (let [all (projects root (propagate/read-config root))
        sorted (do (title "Issues to sort")
                   (try (if-let [found (find-board root)]
                          (run! (fn [[dir]] (sort-out! printers dir found)) all)
                          (normalln "No project named" board "- nothing is sorted"))
                        0
                        (catch clojure.lang.ExceptionInfo e
                          (errorln "The issues are not sorted:" (ex-message e))
                          1)))]
    ;; after: the status of those just sorted is set too
    (title "Issues started, and done but not delivered")
    (doseq [[dir branch] all
            :let [git (partial ship/sh dir "git")]]
      (git "fetch" "-q" "origin")
      (build-issues/refresh! printers (partial ship/gh dir) git (str "origin/" branch)))
    sorted))
