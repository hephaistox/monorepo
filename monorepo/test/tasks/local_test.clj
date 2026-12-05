(ns tasks.local-test
  "`bb local` then `bb latest` on a temporary monorepo of sibling git repos."
  (:require [auto-build.os.cmd :as build-cmd]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(defn- git
  [dir & args]
  (:out-stream (build-cmd/as-string (into ["git"] (map build-cmd/quote-arg) args)
                                    dir)))

(defn- repo
  "A git repo `name` in `root` with the files `files`, committed. Returns its sha."
  [root name files]
  (let [dir (str (fs/path root name))]
    (fs/create-dirs dir)
    (doseq [[f content] files]
      (fs/create-dirs (fs/parent (fs/path dir f)))
      (spit (str (fs/path dir f)) (pr-str content)))
    (git dir "init" "-q" "-b" "main")
    (git dir "add" ".")
    (git dir "-c" "user.name=t" "-c" "user.email=t@example.invalid"
         "commit" "-q" "--allow-empty" "-m" "init")
    (first (git dir "rev-parse" "HEAD"))))

(defn- run-task
  "Runs the monorepo task `task-ns` on `args` in `root`. Returns its output."
  [root task-ns args]
  (:out (p/shell {:dir root, :out :string, :err :string, :continue true}
                 "bb"
                 "-cp"
                 (str (fs/absolutize "monorepo/src")
                      ":"
                      (fs/absolutize "auto_build/src"))
                 "-e"
                 (format
                   "(require '[%s :as t] '[auto-build.echo :refer [level1-header]]) (t/run level1-header %s)"
                   task-ns
                   (pr-str args)))))

(defn- edn-of [root & path] (edn/read-string (slurp (str (apply fs/path root path)))))

(deftest local-then-latest-test
  (let [root (str (fs/create-temp-dir))
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        core-sha (repo root "lib_core" {"deps.edn" {}})
        opti-sha (repo root "lib_opti"
                       {"deps.edn" {:deps {'com.github.hephaistox/lib-core
                                             {:git/sha "old"}}}})
        tool-sha (repo root "tool" {"deps.edn" {}})
        web-sha (repo root "lib_web" {"web_cljc/deps.edn" {}})
        _ (repo root "app"
                {"deps.edn" {:deps {'com.github.hephaistox/lib-opti {:git/sha "old"},
                                    'com.github.hephaistox/missing {:git/sha "old"},
                                    'com.github.hephaistox/lib-web-cljc
                                      {:git/sha "old",
                                       :deps/root "web_cljc",
                                       :hephaistox/dir "../lib_web",
                                       :hephaistox/root "web_cljc"}}},
                 "bb.edn" {:deps {'com.github.hephaistox/tool {:git/sha "old"}}}})
        out (run-task root "tasks.local" ["app"])]
    (testing
      "bb local points the deps at their sibling repo, found from the alias when no :hephaistox/dir is declared"
      (is (= {:local/root "../lib_opti"}
             (get-in (edn-of root "app" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-opti])))
      (is (= "../lib_web/web_cljc"
             (get-in (edn-of root "app" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-web-cljc :local/root]))
          "A sub project, with its declared directory and root")
      (is (= {:local/root "../tool"}
             (get-in (edn-of root "app" "bb.edn")
                     [:deps 'com.github.hephaistox/tool]))
          "The bb.edn tooling")
      (is (= {:local/root "../lib_core"}
             (get-in (edn-of root "lib_opti" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-core]))
          "Transitively, in the deps of the sibling repos"))
    (testing "A dep without sibling repo is told and left as is"
      (is (= {:git/sha "old"}
             (get-in (edn-of root "app" "deps.edn")
                     [:deps 'com.github.hephaistox/missing])))
      (is (str/includes? out "`com.github.hephaistox/missing` has no sibling repo")))
    (run-task root "tasks.latest" ["app"])
    (testing "bb latest pins them back on the current commit of their sibling repo"
      (is (= {:git/sha opti-sha}
             (get-in (edn-of root "app" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-opti])))
      (is (= web-sha
             (get-in (edn-of root "app" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-web-cljc :git/sha])))
      (is (= {:git/sha tool-sha}
             (get-in (edn-of root "app" "bb.edn")
                     [:deps 'com.github.hephaistox/tool])))
      (is (= {:git/sha core-sha}
             (get-in (edn-of root "lib_opti" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-core]))))))
