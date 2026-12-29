(ns tasks.progress-test
  "Where the projects are on their way to production, from what git and GitHub say."
  (:require
   [clojure.test   :refer [deftest is testing]]
   [tasks.progress :as sut]))

(def ^:private config
  {:sites ["site"]
   :target-branches {"app" "la"}})

(deftest kind-of-test
  (testing "REQ-VUE-004 The way to production depends on the kind of project"
    (is (= [:application :site :library] (map #(sut/kind-of config %) ["app" "site" "lib"])))))

(deftest last-version-test
  (testing "REQ-VUE-004 The version in production is the highest one, not a release candidate"
    (is (= "0.10.0" (sut/last-version ["0.9.1" "0.10.0" "0.11.0-rc.1" "demo-v1.0.0"])))
    (is (nil? (sut/last-version ["0.0.8-rc.1"])))))

(defn- run-of
  "A run of `workflow`, over at `end` when it has a `conclusion`."
  [workflow conclusion end]
  {:workflowName workflow
   :status (if conclusion "completed" "in_progress")
   :conclusion conclusion
   :createdAt "2026-01-01T10:00:00Z"
   :updatedAt end})

(def ^:private at-1 "2026-01-01T10:01:00Z")
(def ^:private at-2 "2026-01-01T10:02:00Z")

(deftest step-test
  (testing "REQ-VUE-004 the checks are over when the last one is, a failed or running one is named"
    (is (= {:state :ok
            :at at-2}
           (sut/step ["A" "B"] [(run-of "A" "success" at-1) (run-of "B" "success" at-2)])))
    (is (= {:state :failed
            :names ["A"]}
           (sut/step ["A" "B"] [(run-of "A" "failure" at-1) (run-of "B" "success" at-2)])))
    (is (= {:state :running
            :names ["B"]}
           (sut/step ["A" "B"] [(run-of "A" "success" at-1) (run-of "B" nil at-2)])))
    (is (= {:state :missing
            :names ["A"]}
           (sut/step ["A"] []))))
  (testing
    "REQ-VUE-004 confirmed on the branch it reached, a commit keeps the time of its first success"
    (is (= {:state :ok
            :at at-1}
           (sut/step ["A"]
                     [(run-of "A" "success" at-1)
                      (assoc (run-of "A" nil at-2) :createdAt "2026-01-01T10:01:30Z")])))))

(deftest others-test
  (testing
    "REQ-VUE-004 what nothing waits for is apart, without the deployment nor what did not run"
    (is (= {:state :running
            :names ["CodeQL"]}
           (sut/others ["A"]
                       [(run-of "A" "success" at-1)
                        (run-of "CodeQL" nil at-1)
                        (run-of "Deploy" "success" at-1)
                        (run-of "Dependabot merge" "skipped" at-1)])))
    (is (nil? (sut/others ["A"] [(run-of "A" "success" at-1)])))))

(deftest deployment-test
  (testing "REQ-VUE-004 the last deployment of the commit, as Clever tells it"
    (let [entry (fn [action state commit date]
                  {:action action
                   :state state
                   :commit commit
                   :date date})
          activity [(entry "DEPLOY" "FAIL" "a" 1)
                    (entry "DEPLOY" "OK" "a" 2)
                    (entry "UNDEPLOY" "OK" nil 3)
                    (entry "DEPLOY" "WIP" "b" 4)
                    (entry "DEPLOY" "CANCELLED" "c" 5)]]
      (is (= [{:state :ok
               :at 2}
              {:state :running
               :at 4}
              {:state :failed
               :at 5}
              nil]
             (map #(sut/deployment activity %) ["a" "b" "c" "d"])))))
  (testing "REQ-VUE-004 production is found by the name of the trial environment"
    (is (= ["app" nil nil] (map sut/production-name ["app-la" "app" nil])))))

(deftest parse-refs-test
  (testing "REQ-VUE-004 a tag names its commit"
    (is (= {"refs/heads/main" "a"
            "refs/tags/1.0.0" "c"}
           (sut/parse-refs "a\trefs/heads/main\nb\trefs/tags/1.0.0\nc\trefs/tags/1.0.0^{}")))))

(def ^:private base
  {:kind :application
   :sha "0123456789"
   :at at-1
   :local 0
   :branch "la"
   :target "la"
   :pushed at-1
   :checks {:state :ok
            :at at-2}
   :arrived? true
   :ahead 3})

(def ^:private h1 (sut/hour at-1))
(def ^:private h2 (sut/hour at-2))

(deftest cells-test
  (testing "REQ-VUE-004 an application, a step each, and what waits for production"
    (is (= ["0123456" "+2" h1 (str "✓ " h2) "la" "▶" (str "▶ " h1) "3 waiting"]
           (sut/cells (assoc base
                             :local 2
                             :others {:state :running
                                      :names ["CodeQL"]}
                             :la {:state :running
                                  :at at-1}))))
    (is (= (str "✓ " h2)
           (last (sut/cells (assoc base
                                   :prod
                                   {:state :ok
                                    :at at-1
                                    :over at-2}))))))
  (testing "REQ-VUE-004 a check that fails, the branch not reached"
    (is (= ["✗" "-"]
           (take 2
                 (drop 3
                       (sut/cells (assoc base
                                         :arrived? false
                                         :checks {:state :failed
                                                  :names ["Audit"]})))))))
  (testing "REQ-VUE-004 a site has no trial environment, a library a version"
    (is (= ["" "3 waiting"] (take-last 2 (sut/cells (assoc base :kind :site)))))
    (is (= "-" (last (sut/cells (assoc base :ahead 0)))) "nothing waits")
    (is (= ["1.0.0 +4" "1.0.0" ""]
           (map #(last (sut/cells (merge base {:kind :library} %)))
                [{:version "1.0.0"
                  :ahead 4}
                 {:version "1.0.0"
                  :ahead 0}
                 {:version nil
                  :ahead 0}])))))

(deftest colored-test
  (testing "REQ-VUE-004 what runs stands out, its time with it"
    (is (= "\u001b[32m✓\u001b[0m 10:02  \u001b[1;30;43m▶ 10:05\u001b[0m  \u001b[1;30;43m▶\u001b[0m"
           (sut/colored "✓ 10:02  ▶ 10:05  ▶")))))

(deftest notes-test
  (testing "REQ-VUE-004 what failed, what runs and the state of the clone are named under the table"
    (is (= ["failed: Audit" "running: CodeQL" "changes not committed" "on the branch x"]
           (sut/notes (assoc base
                             :checks {:state :failed
                                      :names ["Audit"]}
                             :others {:state :running
                                      :names ["CodeQL"]}
                             :dirty? true
                             :branch "x"))))
    (is (= ["no"] (sut/notes {:error "no\nmore"})))
    (is (empty? (sut/notes base)))))

(deftest width-test
  (testing "REQ-VUE-004 a line holds in a terminal of 100 characters"
    (is (> 100
           (apply max
                  (count sut/legend)
                  (map count
                       (sut/table [(into ["auto-network-design"]
                                         (sut/cells (assoc base
                                                           :local 12
                                                           :others (:checks base)
                                                           :la (:checks base)
                                                           :ahead 100)))
                                   sut/columns])))))))

(deftest ordered-test
  (testing "REQ-VUE-004 the projects are in the order of a delivery, to be read downwards"
    (is (= ["auto-socle" "z-build" "core" "app"]
           (sut/ordered {"app" #{"core" "z-build"}
                         "core" #{"z-build"}}
                        ["app" "auto-socle" "core" "z-build"])))))

(deftest table-test
  (testing "REQ-VUE-004 one line by project, a project that can't be read included"
    (is (= ["a    -              x" "bcd  can't be read"]
           (sut/table [["a" "-" "x" ""] (into ["bcd"] (sut/cells {:error "no\nmore"}))])))))
