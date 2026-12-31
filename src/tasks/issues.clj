(ns tasks.issues
  "Shows on GitHub which issues are started or done, for every project here, from the commits not delivered yet: `bb la`
  does it for the work it delivers, but a work kept on the computer is not seen before.

  The issues in no project of the organization go to the one named [[triage]], and leave it once in another. It runs here
  and not on GitHub: the automatic addition of its projects takes one repository each, set by hand, and a workflow would need
  one more token, opening the projects of the organization."
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
   [cheshire.core           :as json]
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

(def triage "The title of the project of the issues that are in no other." "À trier")

(defn to-triage
  "What to do for each issue of `issues`, as [[open-issues]] tells it, to be in the project `triage-id` only when it is in no
  other open one: `{:add [issue] :remove [issue]}`, `:item` being the one of an issue to take out."
  [triage-id issues]
  (reduce (fn [todo
               {:keys [projectItems]
                :as issue}]
            (let [items (remove #(get-in % [:project :closed]) (:nodes projectItems))
                  here (first (filter #(= triage-id (get-in % [:project :id])) items))]
              (cond
                (empty? items) (update todo :add conj issue)
                (and here (next items)) (update todo :remove conj (assoc issue :item (:id here)))
                :else todo)))
          {:add []
           :remove []}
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
         "query($owner:String!,$name:String!,$after:String){repository(owner:$owner,name:$name){issues(states:OPEN,first:100,after:$after){pageInfo{hasNextPage endCursor} nodes{id url projectItems(first:20){nodes{id project{id closed}}}}}}}"
         "owner={owner}"
         "name={repo}" (when after [(str "after=" after)]))
        [:repository :issues])
       found (into found nodes)]
      (if (:hasNextPage pageInfo) (recur (:endCursor pageInfo) found) found))))

(defn- triage-id
  "The id of the project [[triage]] of the organization of the project in `dir`, `nil` without one."
  [dir]
  (->>
    (graphql
     dir
     "query($owner:String!){organization(login:$owner){projectsV2(first:100){nodes{id title closed}}}}"
     "owner={owner}")
    :organization
    :projectsV2
    :nodes
    (filter #(and (= triage (:title %)) (not (:closed %))))
    first
    :id))

(defn- sort-out!
  "Puts each open issue of the project in `dir` that is in no project in the one of this `id`, and takes out those in another."
  [{:keys [normalln]} dir id]
  (let [{:keys [add remove]} (to-triage id (open-issues dir))]
    (doseq [{:keys [url]
             issue :id}
            add]
      (graphql
       dir
       "mutation($project:ID!,$issue:ID!){addProjectV2ItemById(input:{projectId:$project,contentId:$issue}){item{id}}}"
       (str "project=" id)
       (str "issue=" issue))
      (normalln "Issue" url "- to sort"))
    (doseq [{:keys [url item]} remove]
      (graphql
       dir
       "mutation($project:ID!,$item:ID!){deleteProjectV2Item(input:{projectId:$project,itemId:$item}){deletedItemId}}"
       (str "project=" id)
       (str "item=" item))
      (normalln "Issue" url "- sorted"))))

(defn run
  "Updates the issues of each project in `root`, one after the other: GitHub slows down who writes too fast. Returns an exit
  code, a failure when the issues can't be sorted."
  [{:keys [title normalln errorln]
    :as printers}
   root]
  (let [all (projects root (propagate/read-config root))
        sorted (do (title "Issues in no project")
                   (try (if-let [id (triage-id root)]
                          (run! (fn [[dir]] (sort-out! printers dir id)) all)
                          (normalln "No project named" triage "- nothing is sorted"))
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
