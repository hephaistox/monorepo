(ns tasks.propagate-test
  "`bb propagate` on a temporary monorepo without any clone, its projects being cloned from local bare repositories. The work on them
  is done elsewhere, in `work`."
  (:require
   [auto-build.tasks.ship         :as ship]
   [babashka.fs                   :as fs]
   [babashka.process              :as p]
   [clojure.edn                   :as edn]
   [clojure.string                :as str]
   [clojure.test                  :refer [deftest is testing]]
   [clojure.test.check            :as tc]
   [clojure.test.check.generators :as gen]
   [clojure.test.check.properties :as prop]
   [tasks.clones                  :as clones]
   [tasks.common                  :refer [auto-build-dir]]
   [tasks.la                      :as la]
   [tasks.propagate               :as sut]))

(defn- git
  [dir & args]
  (let [{:keys [exit out err]} (apply p/shell
                                      {:dir (str dir)
                                       :out :string
                                       :err :string
                                       :continue true}
                                      "git" "-c"
                                      "user.name=t" "-c"
                                      "user.email=t@example.invalid" args)]
    (assert (zero? exit) (str "git " (str/join " " args) ": " err))
    (str/trim out)))

(defn- write-files
  [dir files]
  (doseq [[f content] files]
    (fs/create-dirs (fs/parent (fs/path dir f)))
    (spit (str (fs/path dir f)) (if (string? content) content (pr-str content)))))

(defn- commit!
  "Commits `files` in `dir`. Returns the sha."
  [dir files msg]
  (write-files dir files)
  (git dir "add" ".")
  (git dir "commit" "-q" "-m" msg)
  (git dir "rev-parse" "HEAD"))

(defn- repo!
  "A repo `name` in `work`, its `main` pushed on a bare remote in `remotes`; landing also gets `la`. Returns the sha."
  [work remotes name files]
  (let [dir (fs/path work name)
        bare (str (fs/path remotes (str name ".git")))]
    (fs/create-dirs dir)
    (git dir "init" "-q" "-b" "main")
    ;; `bb propagate` commits with the identity of the repo: none is set on a CI runner
    (git dir "config" "user.name" "t")
    (git dir "config" "user.email" "t@example.invalid")
    (let [sha (commit! dir files "init")]
      (git "." "init" "-q" "--bare" "-b" "main" bare)
      (git dir "remote" "add" "origin" bare)
      (git dir "push" "-q" "origin" "main")
      (when (= "landing" name) (git dir "push" "-q" "origin" "main:la"))
      sha)))

(defn- publish!
  "Commits `files` in `dir` and pushes them on `main`. Returns the sha."
  [dir files msg]
  (let [sha (commit! dir files msg)]
    (git dir "push" "-q" "origin" "HEAD:main")
    sha))

(defn- remote-edn
  "The edn `file` of the branch `branch` of the remote of `name`."
  [remotes name branch file]
  (edn/read-string (git (fs/path remotes (str name ".git")) "show" (str branch ":" file))))

(defn- remote-sha
  [remotes name branch]
  (git (fs/path remotes (str name ".git")) "rev-parse" branch))

(defn- count-commits
  [remotes name from to]
  (count (str/split-lines
          (git (fs/path remotes (str name ".git")) "log" "--oneline" (str from ".." to)))))

(defn- propagate
  "Runs `bb propagate` with `args` in `root`, each project being delivered by `tasks.la-stub`. Returns its output."
  [root args]
  (let
    [cp (str/join
         ":"
         [(fs/absolutize "src") (fs/absolutize "test/unit") (fs/path auto-build-dir "src")])
     no-config (str (fs/path (fs/create-temp-dir) "bb.edn"))
     _ (spit no-config "{}")
     code
     '(do
       (require
        '[tasks.propagate :as t]
        '[tasks.la :as la]
        '[tasks.clones :as clones]
        '[tasks.trials :as trials]
        '[babashka.fs :as fs]
        '[babashka.process :as p]
        '[auto-build.echo :refer [level1-header]])
       (alter-var-root
        (resolve 'la/start-la!)
        (constantly
         (fn
          [dir _ args log]
          (fs/create-dirs (fs/parent log))
          (apply
           p/process
           {:dir dir
            :err :out
            :extra-env {"PROPAGATE_CONFIG" (str (fs/absolutize "projects.edn"))}
            :out (fs/file log)}
           "bb"
           "--config"
           no-config
           "-cp"
           cp
           "-m"
           "tasks.la-stub"
           args))))
       (alter-var-root
        (resolve 'clones/address)
        (constantly
         (fn
          [repository]
          ;; `auto-socle` keeps its name, `lib-core` is in `lib_core`
          (->>
           [repository (clojure.string/replace repository "-" "_")]
           (map (fn [n] (str (fs/path remotes (str n ".git")))))
           (sort-by (complement fs/exists?))
           first))))
       ;; the tests may run in a terminal: nobody is there to try a site
       (alter-var-root (resolve 'trials/terminal?) (constantly (constantly false)))
       (println :exit (t/run level1-header args)))
     {:keys [out err]}
     (p/shell {:dir (str root)
               :out :string
               :err :string
               :continue true}
              "bb"
              "-cp" cp
              "-e" (format "(def cp %s) (def no-config %s) (def remotes %s) (def args %s) %s"
                           (pr-str cp)
                           (pr-str no-config)
                           (pr-str (str (fs/path (fs/parent root) "remotes")))
                           (pr-str args)
                           (pr-str code)))]
    (str out err)))

(deftest layers-test
  (testing "REQ-PPG-001: a project comes after the projects it depends on, peers sorted"
    (is (= [["build"] ["core"] ["opti" "web"] ["sim"]]
           (sut/layers {"core" #{"build"}
                        "web" #{"build" "core"}
                        "opti" #{"core"}
                        "sim" #{"opti" "web"}}
                       #{"build" "core" "web" "opti" "sim"})))
    (is (= #{"core" "web" "opti" "sim"}
           (sut/downstream {"core" #{"build"}
                            "web" #{"build" "core"}
                            "opti" #{"core"}
                            "sim" #{"opti"}}
                           "core")))))

(deftest alias-repo-test
  (is (= "auto_web" (sut/alias-repo ["auto_core" "auto_web"] 'com.github.hephaistox/auto-web-clj)))
  (is (= "auto_core" (sut/alias-repo ["auto_core" "auto_web"] 'com.github.hephaistox/auto-core)))
  (is (nil? (sut/alias-repo ["auto_core"] 'com.github.hephaistox/other))))

(deftest propagate-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root
                       {"projects.edn" {:projects ["tool" "lib_core" "lib_web" "landing"]
                                        :target-branches {"landing" "la"}}})
        tool0 (repo! work remotes "tool" {"deps.edn" {}})
        core0 (repo! work remotes "lib_core" {"deps.edn" {}})
        web0 (repo! work
                    remotes
                    "lib_web"
                    {"deps.edn" {:deps {'com.github.hephaistox/lib-web-sub {:local/root "sub"}}}
                     "sub/deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha core0
                                                                             :hephaistox/dir
                                                                             "../../lib_core"}}}
                     "bb.edn" "{:tasks {gha (System/exit 0)}}"})
        landing0 (repo! work
                        remotes
                        "landing"
                        {"deps.edn"
                         {:deps {'com.github.hephaistox/lib-web-sub {:git/sha web0
                                                                     :deps/root "sub"
                                                                     :hephaistox/dir "../lib_web"
                                                                     :hephaistox/root "sub"}
                                 'com.github.hephaistox/lib-core {:git/sha core0
                                                                  :hephaistox/dir "../lib_core"}}}
                         "bb.edn" {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}})
        other0 (repo! work
                      remotes
                      "other"
                      {"deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha core0
                                                                           :hephaistox/dir
                                                                           "../lib_core"}}}})
        core-pin #(get-in (remote-edn remotes %1 %2 %3)
                          [:deps 'com.github.hephaistox/lib-core :git/sha])]
    (testing
      "REQ-PPG-001 to REQ-PPG-005: a change published by a project reaches the others, each consumer gets its pins in one commit"
      (let [core1 (publish! (fs/path work "lib_core") {"src.clj" "(ns a)"} "change")
            out (propagate root ["lib_core" "--sequence"])
            web1 (remote-sha remotes "lib_web" "main")]
        (is (str/includes? out ":exit 0") out)
        (is (str/includes? out "lib_core → lib_web → landing") "Layers of the topological order")
        (is (= core1 (remote-sha remotes "lib_core" "main")))
        (is (= core1 (core-pin "lib_web" "main" "sub/deps.edn")) "A sub project is pinned")
        (is (= 1 (count-commits remotes "lib_web" web0 "main")))
        (is (= core1 (core-pin "landing" "la" "deps.edn")))
        (is (= web1
               (get-in (remote-edn remotes "landing" "la" "deps.edn")
                       [:deps 'com.github.hephaistox/lib-web-sub :git/sha])))
        (is (= 1 (count-commits remotes "landing" landing0 "la")) "landing pinned once, on both")
        (is (= landing0 (remote-sha remotes "landing" "main"))
            "landing's main is left to its promotion")
        (is (= web0 (git (fs/path work "lib_web") "rev-parse" "HEAD"))
            "The local checkouts are untouched")
        (is (= other0 (remote-sha remotes "other" "main"))
            "A repo out of the `:projects` is never touched")))
    (testing
      "REQ-PPG-007: a project GitHub refuses does not move, its consumers are skipped, those before are delivered"
      (let [web-dir (fs/path work "lib_web")
            _ (git web-dir "pull" "-q" "origin" "main")
            web1 (publish! web-dir {"refused.txt" "yes"} "broken")
            la1 (remote-sha remotes "landing" "la")
            core2 (publish! (fs/path work "lib_core") {"src.clj" "(ns b)"} "change 2")
            out (propagate root ["lib_core" "--sequence"])]
        (is (str/includes? out ":exit 1") out)
        (is (= core2 (remote-sha remotes "lib_core" "main")))
        (is (= web1 (remote-sha remotes "lib_web" "main")) "lib_web keeps its former pins")
        (is (= la1 (remote-sha remotes "landing" "la")))
        (is (str/includes? out "failed - Commit validation fails"))
        (is (str/includes? out "skipped"))
        (testing "REQ-PPG-007: once adapted, it receives the change, and its consumers follow"
          (git web-dir "rm" "-q" "refused.txt")
          (git web-dir "commit" "-q" "-m" "adapted")
          (git web-dir "push" "-q" "origin" "main")
          (let [out (propagate root ["lib_core" "--sequence"])]
            (is (str/includes? out ":exit 0") out)
            (is (= core2 (core-pin "lib_web" "main" "sub/deps.edn")))
            (is (= (remote-sha remotes "lib_web" "main")
                   (get-in (remote-edn remotes "landing" "la" "deps.edn")
                           [:deps 'com.github.hephaistox/lib-web-sub :git/sha])))))))))

(deftest tools-apart-and-except-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root {"projects.edn" {:projects ["tool" "watcher" "busy" "away"]}})
        tool0 (repo! work remotes "tool" {"deps.edn" {}})
        pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        _ (repo! work
                 remotes
                 "watcher"
                 {"bb.edn" {}
                  "tools/bb.edn" (str ";; its tools\n" (pr-str pin) "\n")})
        busy0 (repo! work remotes "busy" {"bb.edn" pin})
        tool1 (publish! (fs/path work "tool") {"src.clj" "(ns a)"} "change")
        out (propagate root ["tool" "--except" "busy"])]
    (testing "REQ-PPG-004: a pin in the bb.edn of a directory of tools follows"
      (is (str/includes? out ":exit 0") out)
      (is (= tool1
             (get-in (remote-edn remotes "watcher" "main" "tools/bb.edn")
                     [:deps 'com.github.hephaistox/tool :git/sha]))))
    (testing "REQ-PPG-002: only the sha changes, the comments of the file stay"
      (is (= (str ";; its tools\n" (str/replace (pr-str pin) tool0 tool1))
             (git (fs/path remotes "watcher.git") "show" "main:tools/bb.edn"))))
    (testing "REQ-PPG-012: an allowed project that can't be read on GitHub is told"
      (is (str/includes? out "they keep their pins: away")))
    (testing "REQ-PPG-015: the project --except names is left alone"
      (is (= busy0 (remote-sha remotes "busy" "main"))))
    (testing "REQ-PPG-015: a name that is no project is told, nothing is pushed"
      (is (str/includes? (propagate root ["tool" "--except" "bsy"]) ":exit 1")))))

(deftest root-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        tool0 (repo! work remotes "tool" {"deps.edn" {}})
        pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        _ (repo! work remotes "auto-socle" {"bb.edn" pin})
        _ (repo! work
                 remotes
                 "monorepo"
                 {"bb.edn" pin
                  ".gitignore" "target\n"
                  ".zprintrc" (slurp ".zprintrc")
                  "projects.edn" {:projects ["tool" "auto-socle" "monorepo"]}})
        _ (git tmp "clone" "-q" (fs/path remotes "monorepo.git") root)
        head #(git root "rev-parse" "HEAD")
        change! #(publish! (fs/path work "tool") {"src.clj" %} %)
        pinned #(get-in (remote-edn remotes % "main" "bb.edn")
                        [:deps 'com.github.hephaistox/tool :git/sha])]
    (testing "REQ-PPG-011: nothing moves with --dry-run, the root neither"
      (let [before (head)]
        (change! "(ns a)")
        (is (str/includes? (propagate root ["tool" "--dry-run"]) ":exit 0"))
        (is (= before (head) (remote-sha remotes "monorepo" "main")))))
    (testing "REQ-PPG-004: the socle and the monorepo receive the change as the others do"
      (let [tool1 (change! "(ns b)")
            out (propagate root ["tool"])]
        (is (str/includes? out ":exit 0") out)
        (is (= tool1 (pinned "auto-socle") (pinned "monorepo")))
        (testing "REQ-PPG-024: the root follows the monorepo"
          (is (str/includes? out "The root is on the commit delivered"))
          (is (= (remote-sha remotes "monorepo" "main") (head))))))
    (testing "REQ-PPG-024: a root with a change not committed is left as it is, and told"
      (let [before (head)
            tool2 (change! "(ns c)")
            _ (spit (str (fs/path root ".zprintrc")) "{}")
            out (propagate root ["tool"])]
        (is (= tool2 (pinned "monorepo")))
        (is (= before (head)))
        (is (= "{}" (slurp (str (fs/path root ".zprintrc")))))
        (is (str/includes? out "it has changes not committed"))
        (git root "checkout" "-q" ".zprintrc")))
    (testing "REQ-PPG-024: so is one on another branch, or with a commit of its own"
      (git root "switch" "-q" "-c" "other")
      (let [before (head)]
        (change! "(ns d)")
        (is (str/includes? (propagate root ["tool"]) "it is not on `main`"))
        (is (= before (head))))
      (git root "switch" "-q" "main")
      (git root "commit" "-q" "--allow-empty" "-m" "own")
      (let [before (head)]
        (change! "(ns e)")
        (is (str/includes? (propagate root ["tool"]) "has work of its own"))
        (is (= before (head)))))
    (fs/delete-tree tmp)))

(deftest only-test
  (let [graph {"core" #{"build"}
               "opti" #{"build" "core"}
               "site" #{"build"}
               "app" #{"core"}}]
    (testing "REQ-PPG-018: what depends on a late project is late too, its own pins not moving yet"
      (is (= #{"core" "opti" "app"} (sut/late-repos graph #{"core"} ["core" "opti" "site" "app"]))))
    (testing "REQ-PPG-018: a project can be updated when none it depends on is late"
      (is (= ["core" "site"] (sut/next-repos graph #{"core" "opti" "site" "app"})))
      (is (= ["app" "opti"] (sut/next-repos graph #{"opti" "app"})))))
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root {"projects.edn" {:projects ["tool" "core" "opti" "site"]}})
        tool0 (repo! work remotes "tool" {"deps.edn" {}})
        tool-pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        core0 (repo! work remotes "core" {"bb.edn" tool-pin})
        opti0 (repo! work
                     remotes
                     "opti"
                     {"bb.edn" tool-pin
                      "deps.edn" {:deps {'com.github.hephaistox/core {:git/sha core0
                                                                      :hephaistox/dir "../core"}}}})
        site0 (repo! work remotes "site" {"bb.edn" tool-pin})
        tool1 (publish! (fs/path work "tool") {"src.clj" "(ns a)"} "change")
        pin #(get-in (remote-edn remotes %1 "main" %2) [:deps %3 :git/sha])]
    (testing "REQ-PPG-018: a project is not updated before the one it depends on"
      (let [out (propagate root ["tool" "--only" "opti"])]
        (is (str/includes? out ":exit 1") out)
        (is (str/includes? out "`core` has to be updated first"))
        (is (= opti0 (remote-sha remotes "opti" "main")))))
    (testing "REQ-PPG-018: only the named project moves, the next ones are told"
      (let [out (propagate root ["tool" "--only" "core"])]
        (is (str/includes? out ":exit 0") out)
        (is (= tool1 (pin "core" "bb.edn" 'com.github.hephaistox/tool)))
        (is (= 1 (count-commits remotes "core" core0 "main")))
        (is (= opti0 (remote-sha remotes "opti" "main")))
        (is (= site0 (remote-sha remotes "site" "main")))
        (is (str/includes? out "by the same command: opti, site"))))
    (testing "REQ-PPG-018: then the next ones, until all are up to date"
      (let [out (propagate root ["tool" "--only" "opti" "--only" "site"])]
        (is (str/includes? out ":exit 0") out)
        (is (= (remote-sha remotes "core" "main")
               (pin "opti" "deps.edn" 'com.github.hephaistox/core)))
        (is (= tool1 (pin "site" "bb.edn" 'com.github.hephaistox/tool)))
        (is (str/includes? out "Every project is up to date"))))
    (testing "REQ-PPG-018: a name that is no project is told"
      (is (str/includes? (propagate root ["tool" "--only" "cor"]) ":exit 1")))
    (fs/delete-tree tmp)))

(deftest wave-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root
                       {"projects.edn" {:projects ["tool" "core" "watcher" "opti" "site"]
                                        :sites ["site"]
                                        :target-branches {"site" "la"}
                                        :local-addresses {"site" "http://localhost:1"}}})
        tool0 (repo! work remotes "tool" {"deps.edn" {}})
        tool-pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        core0 (repo! work
                     remotes
                     "core"
                     {"bb.edn" tool-pin
                      "a.css" "a"})
        _ (repo! work remotes "watcher" {"bb.edn" tool-pin})
        opti0 (repo! work
                     remotes
                     "opti"
                     {"bb.edn" tool-pin
                      "deps.edn" {:deps {'com.github.hephaistox/core {:git/sha core0
                                                                      :hephaistox/dir "../core"}}}})
        site0 (repo! work
                     remotes
                     "site"
                     {"bb.edn" tool-pin
                      "ext_src.edn" {'com.github.hephaistox/core {:files [["a.css" "b.css"]]}}
                      "b.css" "a"})
        site-dir (fs/path work "site")
        _ (git site-dir "push" "-q" "origin" "main:la")
        tool1 (publish! (fs/path work "tool") {"src.clj" "(ns a)"} "change")
        pin #(get-in (remote-edn remotes %1 "main" %2) [:deps %3 :git/sha])]
    (testing "REQ-PPG-019: every project that waits for no other one goes at once, then it stops"
      (let [out (propagate root ["tool"])]
        (is (str/includes? out ":exit 0") out)
        (is (= [tool1 tool1]
               (map #(pin % "bb.edn" 'com.github.hephaistox/tool) ["core" "watcher"])))
        (is (= opti0 (remote-sha remotes "opti" "main")))
        (testing "REQ-PPG-021: a static site waits for the projects it copies files from"
          (is (str/includes? out "by the same command: opti, site")))))
    (testing "REQ-PPG-019: run again, it does the next wave"
      (let [out (propagate root ["tool"])]
        (is (str/includes? out ":exit 0") out)
        (is (= (remote-sha remotes "core" "main")
               (pin "opti" "deps.edn" 'com.github.hephaistox/core)))
        (testing
          "REQ-PPG-021, REQ-CHA-024: a static site not tried, without a terminal, is told with its address, not put online"
          (is (str/includes? out "still to try, by the same command in a terminal"))
          (is (str/includes? out "site - http://localhost:1"))
          (is (str/includes? out "`bb prod` in the directory of each: site"))
          (is (= tool1
                 (get-in (remote-edn remotes "site" "la" "bb.edn")
                         [:deps 'com.github.hephaistox/tool :git/sha])))
          (is (= site0 (remote-sha remotes "site" "main"))))))
    (testing "REQ-PPG-021, REQ-CHA-023: it is not done again, but to try and told until `bb prod`"
      (let [out (propagate root ["tool"])]
        (is (str/includes? out "Now: tool\n") out)
        (is (str/includes? out "site - http://localhost:1"))
        (is (str/includes? out "`bb prod` in the directory of each: site")))
      (git site-dir "fetch" "-q" "origin")
      (git site-dir "push" "-q" "origin" "origin/la:main")
      (is (not (str/includes? (propagate root ["tool"]) "`bb prod`"))))
    (testing "REQ-PPG-021: a file it copies, changed, makes it late"
      (git (fs/path work "core") "pull" "-q" "--rebase" "origin" "main")
      (publish! (fs/path work "core") {"a.css" "new"} "style")
      (let [out (propagate root ["core" "--dry-run"])]
        (is (str/includes? out "Now: core, opti, site") out)))
    (testing "REQ-PPG-021: no project depends on a static site, it is not propagated"
      (is (str/includes? (propagate root ["site"]) ":exit 1")))
    (fs/delete-tree tmp)))

(deftest configuration-test
  (let [{:keys [projects checks target-branches sites]} (sut/read-config ".")]
    (testing "REQ-PPG-005: every project has the checks its target branch waits for, a library too"
      (is (every? (set projects) (concat (keys checks) (keys target-branches) sites)))
      (is (every? checks projects)))))

(deftest watch-runs-test
  (let [run (fn [status conclusion]
              {:workflowName "Commit validation"
               :status status
               :conclusion conclusion
               :url "u"})
        watch (fn [turns]
                (let [turns (atom turns)
                      printed (atom [])]
                  (with-redefs [ship/pause-ms 0
                                sut/watch-minutes 1/10000
                                ship/runs-of
                                (fn [_ _ _]
                                  (let [[r & more] @turns]
                                    (when more (reset! turns more))
                                    (if (= :no-answer r) (throw (ex-info "no" {})) r)))]
                    [(boolean (sut/watch-runs {:normalln (fn [& _])
                                               :errorln #(swap! printed conj %)}
                                              [{:repo "lib"
                                                :dir "."
                                                :sha "s"
                                                :gh "o/lib"}
                                               {:repo "not on github"}]))
                     (count @printed)])))]
    (testing "REQ-PPG-013: at most 15 minutes" (is (= 15 sut/watch-minutes)))
    (testing "REQ-PPG-013: waits for the end of the runs, GitHub not answering being no result"
      (is (= [true 0]
             (watch [:no-answer
                     []
                     [(run "in_progress" "")]
                     [(run "completed" "success") (run "completed" "skipped")]]))))
    (testing "REQ-PPG-013: the documentation is not awaited, whatever becomes of it"
      (doseq [[status conclusion] [["in_progress" ""] ["completed" "failure"]]]
        (is (= [true 0]
               (watch [[(run "completed" "success")
                        (assoc (run status conclusion) :workflowName "Documentation")]])))))
    (testing "REQ-PPG-013: a run that fails, or is not over in time, is told and is a failure"
      (is (= [false 1] (watch [[(run "completed" "success") (run "completed" "failure")]])))
      (is (= [false 1] (watch [[(run "in_progress" "")]]))))))

(deftest layers-property-test
  (testing
    "REQ-PPG-001: in any graph without cycle, each repo comes once, after all those it depends on"
    (let [graph-gen (gen/let [n (gen/choose 1 8)
                              edges (gen/vector (gen/tuple (gen/choose 0 7) (gen/choose 0 7)) 0 20)]
                      ;; a repo only depends on a smaller one: no cycle
                      (reduce (fn [g [a b]] (if (< b a (inc n)) (update g a (fnil conj #{}) b) g))
                              (into {} (for [i (range (inc n))] [i #{}]))
                              edges))
          res (tc/quick-check 200
                              (prop/for-all
                               [graph graph-gen]
                               (let [order (vec (apply concat (sut/layers graph (keys graph))))
                                     rank (zipmap order (range))]
                                 (and (= (count order) (count graph))
                                      (= (set order) (set (keys graph)))
                                      (every? (fn [[r ups]] (every? #(< (rank %) (rank r)) ups))
                                              graph)))))]
      (is (:pass? res) (pr-str (:shrunk res))))))

(deftest nothing-pushed-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        core0 (repo! work
                     remotes
                     "lib_core"
                     {"deps.edn" {}
                      "src.clj" "(ns a)"})
        web0 (repo! work
                    remotes
                    "lib_web"
                    {"deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha core0
                                                                         :hephaistox/dir
                                                                         "../lib_core"}}}})
        core-dir (fs/path work "lib_core")
        untouched? #(and (= %1 (remote-sha remotes "lib_core" "main"))
                         (= web0 (remote-sha remotes "lib_web" "main")))]
    (write-files root {"projects.edn" {:projects ["lib_core" "lib_web" "gone"]}})
    (testing "REQ-VUE-003: an unknown project is told, with the ones available"
      (let [out (propagate root ["lib_cor"])]
        (is (str/includes? out ":exit 1") out)
        (is (str/includes? out "lib_core, lib_web"))))
    (testing "REQ-PPG-012: nothing is done when the project itself can't be read on GitHub"
      (let [out (propagate root ["gone"])]
        (is (str/includes? out ":exit 1") out)
        (is (str/includes? out "`gone` can't be read on GitHub"))
        (is (untouched? core0))))
    (testing "REQ-VUE-008: a commit kept on the computer is not delivered"
      (commit! core-dir {"src.clj" "(ns local)"} "local change")
      (let [out (propagate root ["lib_core"])]
        (is (str/includes? out ":exit 0") out)
        (is (untouched? core0)))
      (git core-dir "reset" "-q" "--hard" "origin/main"))
    (let [core1 (publish! core-dir {"src.clj" "(ns b)"} "change")]
      (testing "REQ-PPG-011: --dry-run shows the commits and pushes nothing"
        (let [out (propagate root ["lib_core" "--dry-run"])]
          (is (str/includes? out ":exit 0") out)
          (is (str/includes? out "deps.edn | 2 +-"))
          (is (untouched? core1)))))
    (testing "REQ-VUE-008: no clone is left in the monorepo"
      (is (= #{".zprintrc" "projects.edn" "target"}
             (set (map (comp str fs/file-name) (fs/list-dir root))))))
    (fs/delete-tree tmp)))

(deftest repos-read-together-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        work (fs/path tmp "work")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        names ["lib_a" "lib_b" "lib_c"]
        shas (into {} (for [n names] [n (repo! work remotes n {"deps.edn" {}})]))
        _ (fs/delete-tree (fs/path remotes "lib_c.git"))
        started (java.util.concurrent.CountDownLatch. (count names))
        together? (atom [])
        errors (atom [])
        sh ship/sh]
    (testing
      "REQ-PPG-017: every remote is asked before any has answered, one not answering is left out"
      (with-redefs [clones/address #(str (fs/path remotes (str (str/replace % "-" "_") ".git")))
                    ship/sh (fn [dir & args]
                              (when (= ["git" "clone"] (take 2 args))
                                (.countDown started)
                                (swap! together? conj
                                  (.await started 5 java.util.concurrent.TimeUnit/SECONDS)))
                              (apply sh dir args))]
        (let [{:keys [projects]
               :as tree}
              (sut/make-tree {:errorln (fn [& msg] (swap! errors conj (str/join " " msg)) nil)}
                             root
                             {}
                             names)]
          (is (= [true true true] @together?))
          (is (= (dissoc shas "lib_c") (update-vals projects :head)))
          (is (= ["`lib_c`: no `main` on GitHub, left out"] @errors))
          (fs/delete-tree (:dir tree)))))))

(deftest checks-read-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        remotes (fs/path tmp "remotes")
        _ (write-files root {sut/config-file {:projects ["lib"]}})
        _ (repo! (fs/path tmp "work") remotes "lib" {"deps.edn" {}})
        seen (atom [])
        say (constantly nil)]
    (testing "REQ-PPG-013: the checks are read in the clones, deleted only after"
      (with-redefs [clones/address #(str (fs/path remotes (str % ".git")))
                    sut/github-repo (constantly "o/lib")
                    sut/private? (constantly false)
                    sut/deliver-projects! (constantly {"lib" {:status :pushed
                                                              :sha "s"}})
                    sut/watch-runs (fn [_ pushed]
                                     (reset! seen (mapv (juxt :dir (comp fs/exists? :dir)) pushed))
                                     true)]
        (is (= 0
               (sut/propagate {:title say
                               :normalln say
                               :errorln say
                               :uri-str identity}
                              root
                              "lib"
                              {})))
        (is (= [true] (map second @seen)))
        (is (not-any? fs/exists? (map first @seen)) "nothing is left")))
    (fs/delete-tree tmp)))

(defn- local-state
  "What a propagation must leave as is in the repo `dir`: files, current branch, local branches."
  [dir]
  [(git dir "status" "--porcelain" "--branch" "--untracked-files=all")
   (git dir "diff")
   (git dir "for-each-ref" "--format=%(refname) %(objectname)" "refs/heads")])

(deftest any-projects-test
  (testing
    "REQ-PPG-003, REQ-PPG-004: whatever the projects, those allowed and the work in progress, the local repos are untouched and only the allowed ones are pushed"
    (let [res
          (tc/quick-check
           6
           (prop/for-all
            [projects
             (gen/vector (gen/hash-map :takes-previous? gen/boolean
                                       :allowed? gen/boolean
                                       :on-branch? gen/boolean
                                       :changed? gen/boolean)
                         1
                         3)]
            (let [tmp (fs/create-temp-dir)
                  root (fs/path tmp "mono")
                  work (fs/path tmp "work")
                  remotes (fs/path tmp "remotes")
                  dep (fn [i sha]
                        {(symbol "com.github.hephaistox" (str "lib-p" i)) {:git/sha sha
                                                                           :hephaistox/dir
                                                                           (str "../lib_p" i)}})
                  names (map #(str "lib_p" %) (range (inc (count projects))))
                  allowed (into #{"lib_p0"}
                                (keep (fn [[n p]] (when (:allowed? p) n)))
                                (map vector (rest names) projects))
                  _ (write-files root {"projects.edn" {:projects (vec allowed)}})
                  _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
                  sha0 (repo! work remotes "lib_p0" {"deps.edn" {}})
                  shas (reduce (fn [shas [i {:keys [takes-previous?]}]]
                                 (let [up (if takes-previous? (dec i) 0)]
                                   (conj shas
                                         (repo! work
                                                remotes
                                                (str "lib_p" i)
                                                {"deps.edn" {:deps (dep up (nth shas up))}}))))
                               [sha0]
                               (map vector (rest (range)) projects))]
              (try (publish! (fs/path work "lib_p0") {"src.clj" "(ns a)"} "change")
                   (doseq [[n {:keys [on-branch? changed?]}] (map vector (rest names) projects)
                           :let [dir (fs/path work n)]]
                     (when on-branch? (git dir "switch" "-q" "-c" "work"))
                     (when changed?
                       (write-files dir
                                    {"deps.edn" "{:deps {}}"
                                     "new.txt" "new"})))
                   (let [state #(mapv (fn [n] (local-state (fs/path work n))) (rest names))
                         before (state)
                         out (propagate root ["lib_p0" "--sequence"])]
                     (and (str/includes? out ":exit 0")
                          (= before (state))
                          (every? (fn [[n sha]]
                                    (or (allowed n) (= sha (remote-sha remotes n "main"))))
                                  (map vector names shas))))
                   (finally (fs/delete-tree tmp))))))]
      (is (:pass? res) (pr-str (:shrunk res))))))

(deftest la-args-test
  (let [dir (fs/create-temp-dir)
        project
        (fn [repo files] (write-files (fs/path dir repo) files) {:dir (str (fs/path dir repo))})
        pin {:git/sha "old"}
        projects {"tool" (project "tool" {"deps.edn" {}})
                  "core" (project "core" {"deps.edn" {}})
                  "app" (project "app"
                                 {"bb.edn" {:deps {'com.github.hephaistox/tool pin}}
                                  "deps.edn" {:deps {'com.github.hephaistox/core pin}}})
                  "site" (project "site"
                                  {"bb.edn" {:deps {'com.github.hephaistox/tool pin}}
                                   "ext_src.edn" {'com.github.hephaistox/core {:files ["a"]}}})}
        printers {:errorln (fn [& _])
                  :normalln (fn [& _])}
        args #(sut/la-args printers projects %1 %2 "told" %3)]
    (testing "REQ-PPG-002: the commits just pushed, and only them, are given to the project"
      (is (= ["--pins-only" "--pin" "com.github.hephaistox/core=new" "--pushed" "told"]
             (args "app" {"core" "new"} {}))))
    (testing "REQ-PPG-006, REQ-PPG-011: with the options of the propagation"
      (is (= ["--pins-only" "--check" "--dry-run" "--pushed" "told"]
             (args "app"
                   {}
                   {:check? true
                    :dry-run? true}))))
    (testing "REQ-PPG-021: a static site is given the commit it copies files from"
      (is (= ["--pins-only" "--pin" "com.github.hephaistox/core=new" "--pushed" "told"]
             (args "site" {"core" "new"} {}))))
    (fs/delete-tree dir)))

(deftest failure-reason-test
  (testing "REQ-PPG-007: the reason is what `bb la` says last"
    (is
     (= "Commit validation fails"
        (sut/failure-reason
         "* Commit\n\u001b[31m! Commit validation fails\u001b[39m\nIts copy is kept in /tmp/a\n"))))
  (testing "REQ-PPG-007: a project whose auto-build is too old is told how to receive the new one"
    (is (str/includes? (sut/failure-reason "Unknown option: \"--pins-only\"\nUsage")
                       "`bb la --keep --pins`"))))

(deftest deliver-projects-test
  (let [root (fs/create-temp-dir)
        said (atom [])
        say (fn [& msg] (swap! said conj (str/join " " msg)) nil)
        projects (into {}
                       (for [r ["a" "b" "c"]]
                         [r {:dir (str root)
                             :repo-dir (str root)
                             :target "main"
                             :private? (= "b" r)}]))
        lock (str (fs/path root "lock"))]
    (testing "REQ-PPG-006: tested here, the projects are delivered one after the other"
      (with-redefs [la/poll-ms 10
                    la/start-la!
                    (fn [_ _ args log]
                      (fs/create-dirs (fs/parent log))
                      (p/process {:out (fs/file log)
                                  :err :out}
                                 "sh"
                                 "-c"
                                 "mkdir \"$1\" && sleep 0.1 && rmdir \"$1\" && printf sha > \"$2\""
                                 "sh"
                                 lock
                                 (last args)))]
        (is (= {"a" :pushed
                "b" :pushed
                "c" :pushed}
               (update-vals (sut/deliver-projects! {:normalln say
                                                    :errorln say
                                                    :subtitle say
                                                    :uri-str identity}
                                                   root
                                                   projects
                                                   {}
                                                   ["a" "b" "c"]
                                                   #{}
                                                   {:check? true})
                            :status)))))
    (testing "REQ-PPG-023: a private repository is told by (P), a public one is not"
      (is (some #{"b (P), on main"} @said))
      (is (some #{"a, on main"} @said)))
    (fs/delete-tree root)))

(deftest private-test
  (let [asked (fn [answer]
                (with-redefs [sut/github-repo (constantly "o/a")
                              ship/sh (constantly answer)]
                  (sut/private? ".")))]
    (testing "REQ-PPG-023: GitHub tells it; no answer is not a private repository, nor a failure"
      (is (true? (asked {:ok? true
                         :out "true"})))
      (is (false? (asked {:ok? true
                          :out "false"})))
      (is (nil? (asked {:ok? false
                        :out ""}))))
    (testing "REQ-PPG-023: it follows the name"
      (is (= "a (P)" (sut/shown {"a" {:private? true}} "a"))))))
