(ns tasks.issues-test
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
   [cheshire.core           :as json]
   [clojure.string          :as str]
   [clojure.test            :refer [deftest is testing]]
   [tasks.issues            :as sut]
   [tasks.propagate         :as propagate]))

(deftest run-test
  (testing
    "REQ-VUE-005: each project cloned here, from the branch its work arrives on, and the monorepo"
    (let [root (str (fs/create-temp-dir))
          asked (atom [])]
      (doseq [d ["lib" "site" "auto-socle"]] (fs/create-dirs (fs/path root d ".git")))
      (with-redefs [propagate/read-config (constantly {:projects ["lib" "site" "absent"]
                                                       :sites ["site"]})
                    propagate/target-branch (fn [_ repo] (if (= "site" repo) "la" "main"))
                    ;; no project to sort in
                    ship/gh (constantly {:ok? true
                                         :out "{}"})
                    ship/sh (constantly {:ok? true
                                         :out ""})
                    build-issues/refresh! (fn [_ _ _ base] (swap! asked conj base))]
        (is (= [(str (fs/path root "lib"))
                (str (fs/path root "site"))
                (str (fs/path root "auto-socle"))
                root]
               (map first (sut/projects root (propagate/read-config root)))))
        (is (= 0
               (sut/run {:title (fn [& _])
                         :normalln (fn [& _])}
                        root)))
        (is (= ["origin/main" "origin/la" "origin/main" "origin/main"] @asked)))
      (fs/delete-tree root))))

(deftest to-triage-test
  (testing
    "REQ-VUE-006: an open issue is added when it is not in the project, sorted when it has no value there, else left"
    (let [issue (fn [id & projects]
                  {:id id
                   :projectItems {:nodes (for [[project value] projects]
                                           {:id (str id project)
                                            :project {:id project}
                                            :fieldValueByName (when value {:name value})})}})]
      (is (= {:add ["none" "other"]
              :sort [["new" "newB"]]}
             (-> (sut/to-triage "B"
                                [(issue "none")
                                 (issue "other" ["P" "Job-shop"])
                                 (issue "new" ["P" "Job-shop"] ["B"])
                                 (issue "to-sort" ["B" "À trier"])
                                 (issue "sorted" ["B" "Job-shop"])])
                 (update :add (partial map :id))
                 (update :sort (partial map (juxt :id :item)))))))))

(deftest sort-out-test
  (testing
    "REQ-VUE-006: an issue GitHub added meanwhile, as the sub-issue of another, is no failure, and both are to be sorted"
    (let [root (str (fs/create-temp-dir))
          reads (atom 0)
          sorted (atom [])
          answer (fn [data]
                   {:ok? true
                    :out (json/generate-string {:data data})})
          field-option {:id "F"
                        :name sut/field
                        :options [{:id "O"
                                   :name sut/triage}]}]
      (with-redefs [propagate/read-config (constantly {:projects []})
                    build-issues/refresh! (constantly nil)
                    ship/sh (constantly {:ok? true
                                         :out ""})
                    ship/gh
                    (fn [_ & args]
                      (let [query (some #(when (str/starts-with? % "query=") %) args)]
                        (cond
                          (str/includes? query "projectsV2")
                          (answer {:organization {:projectsV2
                                                  {:nodes [{:id "B"
                                                            :title sut/board
                                                            :fields {:nodes [{} field-option]}}]}}})
                          (str/includes? query "issues(")
                          (let [there? (< 1 (swap! reads inc))]
                            (answer {:repository
                                     {:issues {:pageInfo {:hasNextPage false}
                                               :nodes (for [id ["parent" "child"]]
                                                        {:id id
                                                         :url id
                                                         :projectItems
                                                         {:nodes (when there?
                                                                   [{:id (str id "-item")
                                                                     :project {:id "B"}}])}})}}}))
                          (str/includes? query "addProjectV2ItemById")
                          (if (some #{"issue=child"} args)
                            {:ok? false
                             :err "gh: Content already exists in this project"}
                            (answer {}))
                          :else (do (swap! sorted conj
                                      (filterv #(re-find #"^(item|field|option)=" %) args))
                                    (answer {})))))]
        (is (= 0
               (sut/run {:title (fn [& _])
                         :normalln (fn [& _])
                         :errorln (fn [& _])}
                        root)))
        (is (= [["item=parent-item" "field=F" "option=O"] ["item=child-item" "field=F" "option=O"]]
               @sorted)))
      (fs/delete-tree root))))
