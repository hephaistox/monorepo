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
  [check status conclusion]
  {:workflowName check
   :status status
   :conclusion conclusion
   :createdAt "2026-01-01"})

(deftest checks-text-test
  (testing "REQ-VUE-004 A check failed, running or missing is named"
    (is (= "checked" (sut/checks-text ["A"] [(run-of "A" "completed" "success")])))
    (is (= "FAILED: A" (sut/checks-text ["A" "B"] [(run-of "A" "completed" "failure")])))
    (is (= "running: A" (sut/checks-text ["A"] [(run-of "A" "in_progress" nil)])))
    (is (= "not checked: A" (sut/checks-text ["A"] [])))))

(def ^:private base
  {:local 0
   :dirty? false
   :branch "main"
   :target "main"
   :sha "0123456789"
   :checks "checked"})

(def ^:private online
  {:status "completed"
   :conclusion "success"})

(deftest cells-test
  (testing "REQ-VUE-004 An application: what la has, and what production waits for"
    (is (= ["2 to deliver, not committed, on x"
            "la 0123456 checked"
            "abcdefa online, 3 waiting for bb prod"]
           (sut/cells (assoc base
                             :kind :application
                             :local 2
                             :dirty? true
                             :branch "x"
                             :target "la"
                             :main "abcdefabc"
                             :deploy online
                             :ahead 3)))))
  (testing "REQ-VUE-004 A site: main is online once deployed"
    (is (= "last deployment FAILED (failure)"
           (last (sut/cells (assoc base
                                   :kind :site
                                   :deploy {:status "completed"
                                            :conclusion "failure"}))))))
  (testing "REQ-VUE-004 A library: its last version"
    (is (= ["1.0.0, 4 since" "1.0.0, up to date" "no version yet"]
           (map #(last (sut/cells (merge base {:kind :library} %)))
                [{:version "1.0.0"
                  :ahead 4}
                 {:version "1.0.0"
                  :ahead 0}
                 {:version nil
                  :ahead 0}])))))

(deftest table-test
  (testing "REQ-VUE-004 One line by project, a project that can't be read included"
    (is (= ["a    -                  x" "bcd  can't be read: no"]
           (sut/table [["a" "-" "x" ""] (into ["bcd"] (sut/cells {:error "no\nmore"}))])))))
