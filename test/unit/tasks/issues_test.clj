(ns tasks.issues-test
  (:require
   [auto-build.tasks.issues :as build-issues]
   [auto-build.tasks.ship   :as ship]
   [babashka.fs             :as fs]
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
    "REQ-VUE-006: an open issue is to be sorted when it is in no open project, and leaves once in another"
    (let [issue (fn [id & projects]
                  {:id id
                   :projectItems {:nodes (for [[project closed] projects]
                                           {:id (str id project)
                                            :project {:id project
                                                      :closed (boolean closed)}})}})]
      (is (= {:add ["none" "closed"]
              :remove [["both" "bothT"]]}
             (-> (sut/to-triage "T"
                                [(issue "none")
                                 (issue "closed" ["old" true])
                                 (issue "here" ["T"])
                                 (issue "here-closed" ["T"] ["old" true])
                                 (issue "both" ["T"] ["P"])
                                 (issue "other" ["P"])])
                 (update :add (partial map :id))
                 (update :remove (partial map (juxt :id :item)))))))))
