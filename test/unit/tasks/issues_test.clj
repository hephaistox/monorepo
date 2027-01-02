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
    "REQ-VUE-005, REQ-VUE-008: every project, without a clone, then the commits of the chantiers, from the branch they arrive on"
    (let [root (str (fs/create-temp-dir))
          read-base (atom [])
          updated (atom [])
          marked (atom nil)
          chantier (fs/path root "chantiers" "file")]
      (fs/create-dirs (fs/path chantier "site" ".git"))
      (spit (str (fs/path chantier "chantier.edn")) "{}")
      (spit (str (fs/path chantier "CLAUDE.md"))
            "## Issues\n\n- [site#7](https://github.com/hephaistox/site/issues/7) Un titre\n")
      ;; no chantier: it is not declared
      (fs/create-dirs (fs/path root "chantiers" "old" "lib_a" ".git"))
      (with-redefs [propagate/read-config (constantly {:projects ["lib_a" "site"]
                                                       :target-branches {"site" "la"}})
                    ;; no project to sort in
                    ship/gh (constantly {:ok? true
                                         :out "{}"})
                    ship/sh (constantly {:ok? true
                                         :out ""})
                    build-issues/refresh!
                    (fn [_ _ git base]
                      (swap! read-base conj [(:out (git "remote" "get-url" "origin")) base])
                      (is (= "" (:out (git "log" "--format=%B%x00" "a..HEAD")))))
                    build-issues/work (fn [_ range] {["hephaistox" "site" range] :started})
                    build-issues/update! (fn [_ _ issues] (swap! updated conj issues))
                    sut/mark! (fn [_ _ chantiers] (reset! marked chantiers) true)]
        (is (= 0
               (sut/run {:title (fn [& _])
                         :normalln (fn [& _])}
                        root)))
        (is (= [["git@github.com:hephaistox/lib-a.git" "origin/main"]
                ["git@github.com:hephaistox/site.git" "origin/la"]
                ["git@github.com:hephaistox/auto-socle.git" "origin/main"]
                ["git@github.com:hephaistox/monorepo.git" "origin/main"]]
               @read-base))
        (testing "REQ-VUE-005: the issues a chantier is for are started, cited by a commit or not"
          (is (= [{["hephaistox" "site" "origin/la..HEAD"] :started}
                  {["hephaistox" "site" 7] :started}]
                 @updated)))
        (testing
          "REQ-CHA-017: the chantier is told on the issues it is for, and those its commits cite"
          (is (= {["hephaistox" "site" "origin/la..HEAD"] "file"
                  ["hephaistox" "site" 7] "file"}
                 @marked))))
      (fs/delete-tree root))))

(deftest missing-test
  (testing
    "REQ-VUE-006: an open issue is added when it is not in the project, whatever others it is in"
    (let [issue (fn [id & projects]
                  {:id id
                   :projectItems {:nodes (for [project projects] {:project {:id project}})}})]
      (is (= ["none" "other"]
             (map :id
                  (sut/missing "B"
                               [(issue "none")
                                (issue "other" "P")
                                (issue "both" "P" "B")
                                (issue "there" "B")])))))))

(deftest add-missing-test
  (testing
    "REQ-VUE-006: an issue GitHub added meanwhile, as the sub-issue of another, is no failure, and no other value is written"
    (let [root (str (fs/create-temp-dir))
          asked (atom [])
          answer (fn [data]
                   {:ok? true
                    :out (json/generate-string {:data data})})]
      (with-redefs [propagate/read-config (constantly {:projects ["lib"]})
                    build-issues/refresh! (constantly nil)
                    ship/sh (constantly {:ok? true
                                         :out ""})
                    ship/gh
                    (fn [_ & args]
                      (let [query (some #(when (str/starts-with? % "query=") %) args)]
                        (cond
                          (str/includes? query "projectsV2")
                          (answer {:organization {:projectsV2 {:nodes [{:id "B"
                                                                        :title sut/board}]}}})
                          (str/includes? query "issues(")
                          (answer {:repository {:issues {:nodes ;; the socle and the monorepo have no issue
                                                         (when (some #{"name=lib"} args)
                                                           (for [id ["parent" "child"]]
                                                             {:id id
                                                              :url id}))}}})
                          :else (do (swap! asked conj
                                      [(boolean (str/includes? query "addProjectV2ItemById"))
                                       (some #(second (re-matches #"issue=(.*)" %)) args)])
                                    (if (some #{"issue=child"} args)
                                      {:ok? false
                                       :err "gh: Content already exists in this project"}
                                      (answer {}))))))]
        (is (= 0
               (sut/run {:title (fn [& _])
                         :normalln (fn [& _])
                         :errorln (fn [& _])}
                        root)))
        (is (= [[true "parent"] [true "child"]] @asked)))
      (fs/delete-tree root))))

(deftest mark-test
  (let [board (fn [& fields]
                {:organization {:projectsV2 {:nodes [{:id "B"
                                                      :title sut/board
                                                      :fields {:nodes (cons {} fields)}}]}}})
        mark
        (fn [fields items chantiers]
          (let [items (atom items)
                written (atom [])
                value (fn [args k]
                        (some #(second (re-matches (re-pattern (str k "=(.*)")) %)) args))
                answer (fn [data]
                         {:ok? true
                          :out (json/generate-string {:data data})})]
            (with-redefs [ship/gh
                          (fn [_ & args]
                            (let [query (value args "query")]
                              (cond
                                (str/includes? query "projectsV2(") (answer (apply board fields))
                                (str/includes? query "createProjectV2Field")
                                (do (swap! written conj [:field (value args "name")])
                                    (answer {:createProjectV2Field {:projectV2Field {:id "C"}}}))
                                (str/includes? query "addProjectV2ItemById")
                                (do (swap! items assoc (value args "issue") nil) (answer {}))
                                (str/includes? query "updateProjectV2ItemFieldValue")
                                (do (is (some #{"-f"} args))
                                    (swap! written conj
                                      (mapv #(value args %) ["item" "field" "text"]))
                                    (answer {}))
                                :else (let [n (value args "number")
                                            text (get @items n ::absent)]
                                        (answer {:repository {:issue (when (not= "99" n)
                                                                       {:id n
                                                                        :projectItems
                                                                        {:nodes
                                                                         (when (not= ::absent text)
                                                                           [{:id (str "item" n)
                                                                             :project {:id "B"}
                                                                             :fieldValueByName
                                                                             (when text
                                                                               {:text
                                                                                text})}])}})}})))))]
              [(sut/mark! {:normalln (fn [& _])
                           :errorln (fn [& _])}
                          "."
                          chantiers)
               @written])))
        issue (fn [n] ["hephaistox" "app" n])
        field {:id "C"
               :name sut/chantier-field}]
    (testing "REQ-CHA-017: the field is created when it is missing"
      (is (= [true [[:field "Chantier"] ["item1" "C" "44"]]] (mark [] {"1" nil} {(issue 1) "44"}))
          "a name made of digits stays a text"))
    (testing
      "REQ-CHA-017: an issue out of the project is added, one already told is left, an unknown one too"
      (is (= [true [["item1" "C" "file"] ["item3" "C" "file"]]]
             (mark [field]
                   {"1" "former"
                    "2" "file"}
                   {(issue 1) "file"
                    (issue 2) "file"
                    (issue 3) "file"
                    (issue 99) "file"}))))
    (testing "REQ-CHA-017: nothing is asked without a chantier" (is (= [true []] (mark [] {} {}))))
    (testing "REQ-CHA-017: what GitHub refuses is told, and stops nothing"
      (with-redefs [ship/gh (constantly {:ok? false
                                         :err "no"})]
        (is (false? (sut/mark! {:errorln (fn [& _])} "." {(issue 1) "file"})))))))
