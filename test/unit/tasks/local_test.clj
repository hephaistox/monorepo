(ns tasks.local-test
  "`bb dirs`, `bb local` then `bb latest` on a temporary monorepo of sibling git repos."
  (:require
   [auto-build.os.cmd             :as build-cmd]
   [babashka.fs                   :as fs]
   [babashka.process              :as p]
   [clojure.edn                   :as edn]
   [clojure.string                :as str]
   [clojure.test                  :refer [deftest is testing]]
   [clojure.test.check            :as tc]
   [clojure.test.check.generators :as gen]
   [clojure.test.check.properties :as prop]
   [tasks.common                  :refer [auto-build-dir]]
   [tasks.latest                  :as latest]
   [tasks.local                   :as local]))

(defn- git
  [dir & args]
  (:out-stream (build-cmd/as-string (into ["git"] (map build-cmd/quote-arg) args) dir)))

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
    (git dir
         "-c"
         "user.name=t" "-c"
         "user.email=t@example.invalid" "commit"
         "-q" "--allow-empty"
         "-m" "init")
    (first (git dir "rev-parse" "HEAD"))))

(defn- run-task
  "Runs the monorepo task `task-ns` on `args` in `root`. Returns its output."
  [root task-ns args]
  (:out (p/shell
         {:dir root
          :out :string
          :err :string
          :continue true}
         "bb"
         "-cp" (str (fs/absolutize "src") ":" (fs/path auto-build-dir "src"))
         "-e"
         (format
          "(require '[%s :as t] '[auto-build.echo :refer [level1-header]]) (t/run level1-header %s)"
          task-ns
          (pr-str args)))))

(defn- edn-of [root & path] (edn/read-string (slurp (str (apply fs/path root path)))))

(deftest dirs-local-latest-test
  (let [root (str (fs/create-temp-dir))
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        core-sha (repo root "lib_core" {"deps.edn" {}})
        opti-sha (repo root
                       "lib_opti"
                       {"deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha "old"}}}})
        tool-sha (repo root "tool" {"deps.edn" {}})
        web-sha (repo root
                      "lib_web"
                      {"lib_web_cljc/deps.edn" {}
                       "lib_web_clj/deps.edn" {:deps {'com.github.hephaistox/lib-web-cljc
                                                      {:local/root "../lib_web_cljc"}}}})
        _ (repo root
                "app"
                {"deps.edn" {:deps {'com.github.hephaistox/lib-opti {:git/sha "old"}
                                    'com.github.hephaistox/missing {:git/sha "old"}
                                    'com.github.hephaistox/lib-web-cljc {:git/sha "old"
                                                                         :deps/root "lib_web_cljc"}
                                    'com.github.hephaistox/lib-web-clj {:git/sha "old"
                                                                        :deps/root "lib_web_clj"}}}
                 "bb.edn" {:deps {'com.github.hephaistox/tool {:git/sha "old"}}}})
        app-deps #(get-in (edn-of root "app" "deps.edn") [:deps %])]
    (testing
      "REQ-BAS-009: without :hephaistox/dir, bb local leaves a dep as is and tells how to declare it"
      (let [out (run-task root "tasks.local" ["app"])]
        (is (= {:git/sha "old"} (app-deps 'com.github.hephaistox/lib-opti)))
        (is (str/includes? out "`bb dirs <project>`"))))
    (let [out (run-task root "tasks.dirs" ["app"])]
      (testing
        "REQ-BAS-010, REQ-BAS-001: bb dirs writes the directory found by a search, transitively"
        (is (= "../lib_opti" (:hephaistox/dir (app-deps 'com.github.hephaistox/lib-opti))))
        (is (= {:hephaistox/dir "../lib_web"
                :hephaistox/root "lib_web_cljc"}
               (select-keys (app-deps 'com.github.hephaistox/lib-web-cljc)
                            [:hephaistox/dir :hephaistox/root]))
            "A sub project of a repo")
        (is (= "../lib_core"
               (get-in (edn-of root "lib_opti" "deps.edn")
                       [:deps 'com.github.hephaistox/lib-core :hephaistox/dir]))))
      (testing "REQ-BAS-010: a dep whose directory isn't found is told"
        (is (nil? (:hephaistox/dir (app-deps 'com.github.hephaistox/missing))))
        (is (str/includes? out "`com.github.hephaistox/missing`: no single sibling repo found"))))
    (run-task root "tasks.local" ["app"])
    (testing "bb local points the deps at their declared directory"
      (is (= "../lib_opti" (:local/root (app-deps 'com.github.hephaistox/lib-opti))))
      (is (= "../lib_web/lib_web_cljc"
             (:local/root (app-deps 'com.github.hephaistox/lib-web-cljc))))
      (is (= "../tool"
             (get-in (edn-of root "app" "bb.edn") [:deps 'com.github.hephaistox/tool :local/root])))
      (is (= "../lib_core"
             (get-in (edn-of root "lib_opti" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-core :local/root])))
      (is (= {:git/sha "old"} (app-deps 'com.github.hephaistox/missing))))
    (run-task root "tasks.latest" ["app"])
    (testing "REQ-BAS-005: bb latest pins them back on the current commit of their directory"
      (is (= opti-sha (:git/sha (app-deps 'com.github.hephaistox/lib-opti))))
      (is (= web-sha (:git/sha (app-deps 'com.github.hephaistox/lib-web-cljc))))
      (is (= tool-sha
             (get-in (edn-of root "app" "bb.edn") [:deps 'com.github.hephaistox/tool :git/sha])))
      (is (= core-sha
             (get-in (edn-of root "lib_opti" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-core :git/sha]))))
    (testing
      "REQ-BAS-011: a sub project taking a sibling sub project of its repo keeps its :local/root"
      (is (= {:local/root "../lib_web_cljc"}
             (get-in (edn-of root "lib_web" "lib_web_clj" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-web-cljc]))))))

(deftest sub-projects-scanned-test
  (testing
    "REQ-BAS-001: bb latest scans the sub projects a project takes from its own repo, and pins their deps"
    (let [root (str (fs/create-temp-dir))
          _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
          core-sha (repo root "lib_core" {"deps.edn" {}})
          _ (repo root
                  "lib_top"
                  {"deps.edn" {:deps {'com.github.hephaistox/lib-top-sub {:local/root
                                                                          "lib_top_sub"}}}
                   "lib_top_sub/deps.edn" {:deps {'com.github.hephaistox/lib-core
                                                  {:git/sha "old"
                                                   :hephaistox/dir "../../lib_core"}}}})]
      (run-task root "tasks.latest" ["lib_top"])
      (is (= {:local/root "lib_top_sub"}
             (get-in (edn-of root "lib_top" "deps.edn") [:deps 'com.github.hephaistox/lib-top-sub]))
          "The sub project itself is never pinned")
      (is (= core-sha
             (get-in (edn-of root "lib_top" "lib_top_sub" "deps.edn")
                     [:deps 'com.github.hephaistox/lib-core :git/sha]))))))

(defn- push!
  "Gives the repo `name` of `root` a bare remote `origin` and pushes its `main` there."
  [root name]
  (let [dir (str (fs/path root name))
        bare (str (fs/path root ".remotes" (str name ".git")))]
    (fs/create-dirs (fs/parent bare))
    (git dir "clone" "-q" "--bare" dir bare)
    (git dir "remote" "add" "origin" bare)
    (git dir "fetch" "-q" "origin")))

(defn- commit!
  "Commits in the repo `name` of `root` the file `f` with `content`. Returns the new sha."
  [root name f content]
  (let [dir (str (fs/path root name))]
    (spit (str (fs/path dir f)) content)
    (git dir "add" ".")
    (git dir "-c" "user.name=t" "-c" "user.email=t@example.invalid" "commit" "-q" "-m" "change")
    (first (git dir "rev-parse" "HEAD"))))

(deftest local-when-needed-test
  (let [root (str (fs/create-temp-dir))
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        core-sha (repo root
                       "lib_core"
                       {"deps.edn" {}
                        "src.clj" "core"})
        opti-sha (repo root
                       "lib_opti"
                       {"deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha "old"
                                                                            :hephaistox/dir
                                                                            "../lib_core"}}}})
        tool-sha (repo root "tool" {"deps.edn" {}})
        _ (repo root
                "app"
                {"deps.edn" {:deps {'com.github.hephaistox/lib-opti {:git/sha "old"
                                                                     :hephaistox/dir "../lib_opti"}
                                    'com.github.hephaistox/lib-core {:git/sha "old"
                                                                     :hephaistox/dir
                                                                     "../lib_core"}}}
                 "bb.edn" {:deps {'com.github.hephaistox/tool {:git/sha "old"}}}})
        _ (doseq [r ["lib_core" "lib_opti" "tool"]] (push! root r))
        app-dep #(get-in (edn-of root "app" "deps.edn") [:deps %])
        opti #(app-dep 'com.github.hephaistox/lib-opti)
        core #(app-dep 'com.github.hephaistox/lib-core)
        tool #(get-in (edn-of root "app" "bb.edn") [:deps 'com.github.hephaistox/tool])]
    (testing
      "REQ-BAS-003, REQ-BAS-012: clean and pushed, a dependency is pinned on its current commit, not made local"
      (run-task root "tasks.local" ["app"])
      (is (= opti-sha (:git/sha (opti))))
      (is (nil? (:local/root (opti))))
      (is (= core-sha (:git/sha (core))))
      (is (= tool-sha (:git/sha (tool))) "The tooling of bb.edn as well"))
    (testing "REQ-BAS-004, REQ-BAS-012: --all makes every dependency local"
      (run-task root "tasks.local" ["app" "--all"])
      (is (= ["../lib_opti" "../lib_core" "../tool"] (map :local/root [(opti) (core) (tool)]))))
    (testing "REQ-BAS-002: a change in progress makes the dependency local, and the ones taking it"
      (spit (str (fs/path root "lib_core" "src.clj")) "changed")
      (let [out (run-task root "tasks.local" ["app"])]
        (is (= "../lib_core" (:local/root (core))))
        (is (= "../lib_opti" (:local/root (opti)))
            "lib_opti takes lib_core: by its sha, it would not see the change")
        (is (= "../lib_core"
               (get-in (edn-of root "lib_opti" "deps.edn")
                       [:deps 'com.github.hephaistox/lib-core :local/root])))
        (is (str/includes? out "its repo has a change in progress"))
        (is (= tool-sha (:git/sha (tool))) "An independent dependency stays pinned"))
      (git (str (fs/path root "lib_core")) "checkout" "-q" "--" "src.clj"))
    (testing "REQ-BAS-002: a change of the pins only (deps.edn, bb.edn) is not a change in progress"
      (run-task root "tasks.local" ["app"])
      (is (= core-sha (:git/sha (core))))
      (is (= opti-sha (:git/sha (opti)))))
    (testing
      "REQ-BAS-002, REQ-BAS-006: a commit not pushed makes the dependency local; bb latest pins it but tells it"
      (let [new-opti (commit! root "lib_opti" "src.clj" "opti")]
        (run-task root "tasks.local" ["app"])
        (is (= "../lib_opti" (:local/root (opti))))
        (is (= core-sha (:git/sha (core))) "Its own dependency, pushed, stays pinned")
        (let [out (run-task root "tasks.latest" ["app"])]
          (is (= new-opti (:git/sha (opti))))
          (is (str/includes? out "a commit not pushed")))))))

(deftest unknown-project-test
  (testing "REQ-VUE-003: an unknown project is told, with the ones available"
    (let [root (str (fs/create-temp-dir))]
      (repo root "lib_core" {"deps.edn" {}})
      (doseq [task ["tasks.local" "tasks.latest" "tasks.dirs" "tasks.status"]]
        (let [out (run-task root task ["lib_cor"])]
          (is (str/includes? out "not a valid monorepo git repo") task)
          (is (str/includes? out "lib_core") task))))))

(deftest round-trip-test
  (testing
    "REQ-BAS-013: local then pinned on the same commit, any dependency declaring its url and root is unchanged"
    (let [text (gen/not-empty gen/string-alphanumeric)
          res (tc/quick-check 200
                              (prop/for-all
                               [sha text url text root text dir text path text]
                               (let [dep {:git/sha sha
                                          :git/url url
                                          :deps/root root
                                          :hephaistox/url url
                                          :hephaistox/root root
                                          :hephaistox/dir dir}]
                                 (= dep (latest/pinned-dep (local/local-dep dep path) sha)))))]
      (is (:pass? res) (pr-str (:shrunk res))))))

(def ^:private projects-gen
  "Projects without cycle, each one as `{:deps, :sub-deps}`: the numbers of the smaller projects it takes itself, and by
  a sub project of its repo, `nil` without one."
  (gen/let [n (gen/choose 1 4)]
    (apply gen/tuple
           (for [i (range n)]
             (let [smaller (if (zero? i) (gen/return #{}) (gen/set (gen/choose 0 (dec i))))]
               (gen/hash-map :deps smaller :sub-deps (gen/one-of [(gen/return nil) smaller])))))))

(defn- lib [i] (symbol "com.github.hephaistox" (str "lib-p" i)))

(defn- write-projects
  "Writes `projects` in `root`, every dependency on an old commit. Returns the current sha of each repo."
  [root projects]
  (let [deps (fn [up is]
               (into {}
                     (for [i is]
                       [(lib i)
                        {:git/sha "old"
                         :hephaistox/dir (str up "lib_p" i)}])))]
    (into {"tool" (repo root "tool" {"deps.edn" {}})}
          (map-indexed
           (fn [i
                {is :deps
                 :keys [sub-deps]}]
             (let [sub (symbol "com.github.hephaistox" (str "lib-p" i "-sub"))
                   dir (str "lib_p" i)]
               [dir
                (repo root
                      dir
                      (cond-> {"deps.edn" {:deps (cond-> (deps "../" is)
                                                   sub-deps (assoc sub {:local/root "sub"}))}
                               "bb.edn" {:deps {'com.github.hephaistox/tool {:git/sha "old"}}}}
                        sub-deps (assoc "sub/deps.edn" {:deps (deps "../../" sub-deps)})))])))
          projects)))

(defn- reachable
  "The numbers of the projects the last one of `projects` takes, itself included."
  [projects]
  (loop [[i & is] [(dec (count projects))]
         found #{}]
    (cond
      (nil? i) found
      (found i) (recur is found)
      :else (let [{:keys [deps sub-deps]} (nth projects i)]
              (recur (concat is deps sub-deps) (conj found i))))))

(defn- moved?
  "Is each dependency of each project the last one takes as `dep-ok?` (of its repo and its value) wants it, the sub
  projects still taken from their repo, and the other projects untouched?"
  [root projects dep-ok?]
  (let [found (reachable projects)]
    (every? (fn [i]
              (let [dir (str "lib_p" i)
                    {:keys [sub-deps]} (nth projects i)
                    all (:deps (edn-of root dir "deps.edn"))
                    sub (symbol "com.github.hephaistox" (str "lib-p" i "-sub"))
                    ok? (if (found i) dep-ok? (fn [_ dep] (= "old" (:git/sha dep))))]
                (and (= (when sub-deps {:local/root "sub"}) (get all sub))
                     (every? (fn [[alias dep]] (ok? (str/replace (name alias) "-" "_") dep))
                             (concat (dissoc all sub)
                                     (when sub-deps (:deps (edn-of root dir "sub" "deps.edn")))
                                     (:deps (edn-of root dir "bb.edn")))))))
            (range (count projects)))))

(deftest any-projects-test
  (testing
    "REQ-BAS-001, REQ-BAS-011, REQ-BAS-012: in any projects, each dependency taken is moved, by a sub project and by bb.edn too, and a sub project never is"
    (let [res (tc/quick-check
               8
               (prop/for-all
                [projects projects-gen]
                (let [root (str (fs/create-temp-dir))
                      _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
                      shas (write-projects root projects)
                      target (str "lib_p" (dec (count projects)))]
                  (try (run-task root "tasks.latest" [target])
                       (and (moved? root projects (fn [repo dep] (= (shas repo) (:git/sha dep))))
                            (do (run-task root "tasks.local" [target "--all"])
                                (moved? root
                                        projects
                                        (fn [repo dep]
                                          (and (nil? (:git/sha dep))
                                               (str/ends-with? (str (:local/root dep))
                                                               (str "../" repo)))))))
                       (finally (fs/delete-tree root))))))]
      (is (:pass? res) (pr-str (:shrunk res))))))
