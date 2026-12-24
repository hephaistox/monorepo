(ns tasks.chain-test
  "What the chain of the monorepo runs, and what its README shows of it, read in their files."
  (:require
   [auto-build.echo            :refer [level1-header]]
   [auto-build.tasks.resources :as build-resources]
   [babashka.fs                :as fs]
   [clojure.edn                :as edn]
   [clojure.string             :as str]
   [clojure.test               :refer [deftest is testing]]))

(defn- workflow [file] (slurp (str (fs/path ".github" "workflows" file))))

(def tasks (:tasks (edn/read-string (slurp "bb.edn"))))

(deftest gha-test
  (testing
    "REQ-LVR-003, REQ-OTL-003, REQ-OTL-005: `bb gha` runs every check, and each one is a task of the project"
    (let [checks (->> (get-in tasks ['gha :task])
                      flatten
                      (tree-seq coll? seq)
                      (filter #(and (string? %) (str/starts-with? % "bb "))))]
      (is (= #{"bb lint" "bb test" "bb deps-check" "bb resources" "bb vulns" "bb docs"}
             (set checks)))
      (is (every? #(contains? tasks (symbol (subs % 3))) checks))))
  (testing "REQ-LVR-003: « Commit validation » runs no other task, `bb prepare` only fetching"
    (is (= #{"gha" "prepare"}
           (->> (workflow "commit_validation.yml")
                (re-seq #"(?m)^\s+(?:if )?bb ([a-z-]+)")
                (map second)
                set)))))

(deftest vulnerabilities-test
  (testing
    "REQ-OTL-003, REQ-OTL-004: every morning, the vulnerabilities are looked for, then the issue of the steps written"
    (let [text (workflow "vulnerabilities.yml")
          search (str/index-of text "if bb vulns")
          issue (str/index-of text "bb -m auto-build.tasks.vulns >")]
      (is (re-find #"cron: '\d+ \d+ \* \* \*'" text))
      (is (and search issue (< search issue))))))

(deftest badges-test
  (testing
    "socle:REQ-DPT-008: the README shows the state of each workflow, but the one merging the proposals of Dependabot"
    (let [readme (slurp "README.org")]
      (doseq [file (map (comp str fs/file-name) (fs/glob ".github/workflows" "*.yml"))
              :when (not= "dependabot_merge.yml" file)]
        (is (str/includes? readme (str "actions/workflows/" file "/badge.svg")) file)))))

(deftest resources-test
  (testing "REQ-OTL-005: every image of the repository is in the list of the README"
    (is (zero? (build-resources/resources
                (assoc level1-header :title (fn [& _]) :normalln (fn [& _]))
                ".")))))
