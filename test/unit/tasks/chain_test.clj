(ns tasks.chain-test
  "What the chain of the monorepo runs, and what its README shows of it, read in their files."
  (:require
   [auto-build.echo            :refer [level1-header]]
   [auto-build.tasks.resources :as build-resources]
   [babashka.fs                :as fs]
   [babashka.process           :as p]
   [clojure.edn                :as edn]
   [clojure.string             :as str]
   [clojure.test               :refer [deftest is testing]]
   [tasks.common               :refer [auto-build-dir]]))

(defn- workflow [file] (slurp (str (fs/path ".github" "workflows" file))))

(def tasks (:tasks (edn/read-string (slurp "bb.edn"))))

(deftest gha-test
  (testing
    "REQ-LVR-003, REQ-OTL-003, REQ-OTL-005: `bb gha` runs every check, and each one is a task of the project"
    (let [checks (->> (get-in tasks ['gha :task])
                      flatten
                      (tree-seq coll? seq)
                      (filter #(and (string? %) (str/starts-with? % "bb "))))]
      (is (= #{"bb lint" "bb test" "bb deps-check" "bb delivery-check" "bb resources" "bb vulns"
               "bb docs"}
             (set checks)))
      (is (every? #(contains? tasks (symbol (subs % 3))) checks))))
  (testing "REQ-LVR-003: « Commit validation » runs no other task, `bb prepare` only fetching"
    (is (= #{"gha" "prepare"}
           (->> (workflow "commit_validation.yml")
                (re-seq #"(?m)^\s+(?:if )?bb ([a-z-]+)")
                (map second)
                set)))))

;; The former names are written in two parts, for a search of them in the repository to find nothing
(deftest delivery-tasks-test
  (testing
    "REQ-LVR-003, REQ-LVR-004: the path of a commit has the names of every project, and no former one"
    (is (every? tasks ['local 'bp 'la 'prod]))
    (is (not-any? tasks (map symbol ["try" (str "claude-" "ship") (str "claude-" "promote")]))))
  (testing "REQ-LVR-004: without a version as 1.2.3, nothing is tagged"
    (doseq [args [["prod"] ["prod" "v1"] ["prod" "1.2.3" "1.2.4"]]]
      (let [{:keys [exit out err]} (apply p/shell
                                          {:continue true
                                           :out :string
                                           :err :string}
                                          "bb"
                                          args)]
        (is (not (zero? exit)) args)
        (is (str/includes? (str out err) "A version is asked") args)))))

(deftest pinned-tooling-test
  (testing
    "REQ-OTL-001: auto-build is a commit, that the tasks run on, and not the directory beside"
    (is (= [:git/sha]
           (keys (get-in (edn/read-string (slurp "bb.edn"))
                         [:deps 'com.github.hephaistox/auto-build]))))
    ;; `bb chantier test` preloads the one beside, on purpose (REQ-CHA-002); neither `bb la` nor GitHub does
    (is (or (str/includes? (str (System/getenv "BABASHKA_PRELOADS")) "add-classpath")
            (not (fs/starts-with? auto-build-dir (fs/canonicalize "."))))))
  (testing
    "REQ-OTL-002: the versions of the tools and their checksums are fixed here, and every workflow reads them"
    (let [versions (->> (slurp ".github/tool-versions.env")
                        (re-seq #"(?m)^([A-Z0-9_]+)=\S+$")
                        (map second)
                        set)]
      (is (every? versions
                  ["BB_VERSION" "CLOJURE_CLI_VERSION" "FD_VERSION" "FD_SHA256" "SPECY_REF"]))
      (doseq [file (map (comp str fs/file-name) (fs/glob ".github/workflows" "*.yml"))
              used (map second (re-seq #"\$\{\{ env\.([A-Z0-9_]+) \}\}" (workflow file)))]
        (is (versions used) (str file " " used))))))

(deftest shared-files-test
  (testing "REQ-OTL-006: the shared workflows are the ones of the auto-build pinned"
    (doseq [file (get-in (edn/read-string (slurp "ext_src.edn"))
                         ['com.github.hephaistox/auto-build :files])
            :when (not= ".github/tool-versions.env" file)]
      (is (= (slurp (str (fs/path auto-build-dir file))) (slurp file))
          (str file ": run `bb copy`")))))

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
