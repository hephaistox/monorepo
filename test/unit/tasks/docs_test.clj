(ns tasks.docs-test
  "`bb docs`: what stops it, and how it takes codox from auto-build. The chain runs it for real."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.string   :as str]
   [clojure.test     :refer [deftest is testing]]
   [tasks.common     :refer [auto-build-dir]]
   [tasks.docs       :as sut]))

(deftest codox-alias-test
  (testing "REQ-DOC-002: codox comes from auto-build, the project described is the monorepo"
    (let [alias (sut/codox-alias {:aliases {:codox {:exec-fn 'codox.main/generate-docs
                                                    :exec-args {:name "auto-build"
                                                                :doc-paths ["docs/codox"]}
                                                    :extra-deps {'codox/codox {:mvn/version
                                                                               "1"}}}}})]
      (is (= {'codox/codox {:mvn/version "1"}} (:extra-deps alias)))
      (is (= "Hephaistox monorepo" (get-in alias [:exec-args :name])))
      (is (= ["src"] (get-in alias [:exec-args :source-paths])))
      (is (nil? (get-in alias [:exec-args :doc-paths]))))))

(deftest hand-pages-test
  (testing "REQ-DOC-002: the pages written by hand, and the images they show"
    (let [dir (str (fs/create-temp-dir))
          site (str (fs/create-temp-dir))]
      (doseq [f ["b.md" "a.md" "a.svg"]] (spit (str (fs/path dir f)) f))
      (is (= ["a.md" "b.md"] (map fs/file-name (sut/hand-pages dir))))
      (sut/copy-images! dir site)
      (is (= ["a.svg"] (map fs/file-name (fs/list-dir site))))
      (is (nil? (sut/hand-pages (str (fs/path dir "none")))))))
  (testing "REQ-DOC-002: every image shown by a page of the monorepo exists"
    (doseq [page (sut/hand-pages "docs/codox")
            [_ image] (re-seq #"!\[[^\]]*\]\(([^)]+)\)" (slurp page))]
      (is (fs/exists? (fs/path "docs/codox" image)) (str page " shows " image)))))

(defn- docs
  "Runs `bb docs` in `root`, with a `specy` that always fails. Returns its output."
  [root]
  (let [bin (fs/path root "bin")
        specy (fs/path bin "specy")]
    (fs/create-dirs bin)
    (spit (str specy) "#!/bin/sh\nexit 1\n")
    (fs/set-posix-file-permissions specy "rwxr-xr-x")
    (let
      [{:keys [out err]}
       (p/shell
        {:dir root
         :out :string
         :err :string
         :continue true
         :extra-env {"PATH" (str bin ":" (System/getenv "PATH"))}}
        "bb"
        "-cp" (str (fs/absolutize "src") ":" (fs/path auto-build-dir "src"))
        "-e"
        "(require '[tasks.docs :as t] '[auto-build.echo :refer [level1-header]]) (println :exit (t/run level1-header))")]
      (str out err))))

(deftest incomplete-test
  (testing
    "REQ-DOC-003: no model, or one that can't be converted: a failure, and the former documentation is kept"
    (let [root (str (fs/create-temp-dir))
          page (fs/path root "target" "site" "index.html")]
      (fs/create-dirs (fs/parent page))
      (spit (str page) "former")
      (let [out (docs root)]
        (is (str/includes? out ":exit 1") out)
        (is (str/includes? out "No Specy model")))
      (fs/create-dirs (fs/path root "specs"))
      (spit (str (fs/path root "specs" "a.prd")) "")
      (let [out (docs root)]
        (is (not (str/includes? out ":exit 0")) out)
        (is (str/includes? out "a.prd")))
      (is (= "former" (slurp (str page)))))))
