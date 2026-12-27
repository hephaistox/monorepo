(ns tasks.propagate-test
  "`bb propagate` on a temporary monorepo whose repos push to local bare remotes."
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
   [tasks.common                  :refer [auto-build-dir]]
   [tasks.propagate               :as sut]
   [tasks.shared                  :as shared]))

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
  "A repo `name` in `root`, its `main` pushed on a bare remote in `remotes`; landing also gets `la`. Returns the sha."
  [root remotes name files]
  (let [dir (fs/path root name)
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
  "Runs `bb propagate` with `args` in `root`. Returns its output."
  [root args]
  (let
    [{:keys [out err]}
     (p/shell
      {:dir (str root)
       :out :string
       :err :string
       :continue true}
      "bb"
      "-cp" (str (fs/absolutize "src") ":" (fs/path auto-build-dir "src"))
      "-e"
      (format
       "(require '[tasks.propagate :as t] '[auto-build.echo :refer [level1-header]])
                            (println :exit (t/run level1-header %s))"
       (pr-str args)))]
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

(deftest commit-message-test
  (is
   (=
    "Épinglages : auto-core fa09108, auto-web 2de1581, fichiers partagés recopiés\n\nbb propagate auto_core"
    (sut/commit-message {"auto_web" "2de15811dd"
                         "auto_core" "fa091087aa"}
                        true
                        "auto_core"))))

(deftest propagate-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root
                       {"resources/propagate.edn" {:projects ["tool" "lib_core" "lib_web" "landing"]
                                                   :target-branches {"landing" "la"}}})
        tool0 (repo! root remotes "tool" {"deps.edn" {}})
        core0 (repo! root remotes "lib_core" {"deps.edn" {}})
        web0 (repo! root
                    remotes
                    "lib_web"
                    {"deps.edn" {:deps {'com.github.hephaistox/lib-web-sub {:local/root "sub"}}}
                     "sub/deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha core0
                                                                             :hephaistox/dir
                                                                             "../../lib_core"}}}
                     "bb.edn" "{:tasks {gha (System/exit 0)}}"})
        landing0 (repo! root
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
        other0 (repo! root
                      remotes
                      "other"
                      {"deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha core0
                                                                           :hephaistox/dir
                                                                           "../lib_core"}}}})
        core-pin #(get-in (remote-edn remotes %1 %2 %3)
                          [:deps 'com.github.hephaistox/lib-core :git/sha])]
    (testing
      "REQ-PPG-001 to REQ-PPG-005: a change on the local main of a project is pushed, then each consumer gets its pins in one commit"
      (let [core1 (commit! (fs/path root "lib_core") {"src.clj" "(ns a)"} "change")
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
        (is (= web0 (git (fs/path root "lib_web") "rev-parse" "HEAD"))
            "The local checkouts are untouched")
        (is (= other0 (remote-sha remotes "other" "main"))
            "A repo out of the `:projects` is never touched")))
    (testing
      "REQ-PPG-006, REQ-PPG-007: out of github, a branch of the change name whose tests fail is not pushed, its consumers skipped"
      (let [web1 (remote-sha remotes "lib_web" "main")
            la1 (remote-sha remotes "landing" "la")
            web-dir (fs/path root "lib_web")]
        (git web-dir "switch" "-q" "-c" "adapt")
        (commit! web-dir
                 {"adapted.txt" "yes"
                  "bb.edn" "{:tasks {gha (System/exit 1)}}"}
                 "adapt")
        (git web-dir "switch" "-q" "main")
        (let [core2 (commit! (fs/path root "lib_core") {"src.clj" "(ns b)"} "change 2")
              out (propagate root ["lib_core" "--sequence" "--branch" "adapt"])]
          (is (str/includes? out ":exit 1") out)
          (is (= core2 (remote-sha remotes "lib_core" "main")))
          (is (= web1 (remote-sha remotes "lib_web" "main")) "lib_web keeps its former pins")
          (is (= la1 (remote-sha remotes "landing" "la")))
          (is (str/includes? out "its tests fail"))
          (is (str/includes? out "skipped")))))
    (testing
      "REQ-PPG-006, REQ-PPG-008: once its tests pass, npm packages installed, the adaptation is pushed, its consumers follow"
      (let [web-dir (fs/path root "lib_web")
            core2 (remote-sha remotes "lib_core" "main")]
        (git web-dir "switch" "-q" "adapt")
        (commit!
         web-dir
         {"bb.edn"
          "{:tasks {gha (System/exit (if (babashka.fs/exists? \"node_modules/tool/package.json\") 0 1))}}"
          "package.json"
          "{\"name\":\"web\",\"version\":\"1.0.0\",\"dependencies\":{\"tool\":\"file:tool\"}}"
          "package-lock.json"
          "{\"name\":\"web\",\"version\":\"1.0.0\",\"lockfileVersion\":3,\"packages\":{\"\":{\"name\":\"web\",\"version\":\"1.0.0\",\"dependencies\":{\"tool\":\"file:tool\"}},\"node_modules/tool\":{\"resolved\":\"tool\",\"link\":true},\"tool\":{\"version\":\"1.0.0\"}}}"
          "tool/package.json" "{\"name\":\"tool\",\"version\":\"1.0.0\"}"}
         "tests fixed, that need an npm package")
        (git web-dir "switch" "-q" "main")
        (let [out (propagate root ["lib_core" "--sequence" "--branch" "adapt"])]
          (is (str/includes? out ":exit 0") out)
          (is (= "yes" (git (fs/path remotes "lib_web.git") "show" "main:adapted.txt")))
          (is (= core2 (core-pin "lib_web" "main" "sub/deps.edn")))
          (is (= (remote-sha remotes "lib_web" "main")
                 (get-in (remote-edn remotes "landing" "la" "deps.edn")
                         [:deps 'com.github.hephaistox/lib-web-sub :git/sha]))))))))

(deftest adaptation-tested-by-its-chain-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        sha (repo! root remotes "app" {"bb.edn" "{:tasks {gha (System/exit 1)}}"})
        dir (str (fs/path root "app"))
        opened (atom [])
        printers {:normalln (fn [& _])
                  :errorln (fn [& _])}
        process (fn [opts]
                  (reset! opened [])
                  (with-redefs [sut/pin-project! (constantly [])
                                sut/format-changed! (constantly nil)
                                shared/copy-beside! (constantly nil)
                                sut/github-repo (constantly "hephaistox/app")
                                ship/open-proposal! (fn [_ _ sha _] (swap! opened conj sha))]
                    (#'sut/process-project
                     printers
                     {"app" {:dir dir
                             :repo-dir dir
                             :base "former"
                             :target "main"
                             :branch? true}}
                     "app"
                     "lib"
                     opts)))]
    (testing
      "REQ-PPG-006: on github, an adaptation is pushed on its branch without being tested here"
      (is (= :proposed (:status (process {}))))
      (is (= [sha] @opened)))
    (testing "REQ-PPG-006: --check tests it here, and pushes nothing when its tests fail"
      (is (= {:status :failed
              :reason "its tests fail"}
             (process {:check? true})))
      (is (empty? @opened)))
    (testing "REQ-PPG-006: a mere pin is not tested here, an adaptation that no chain tests is"
      (is (not (sut/tested-here? nil nil nil)))
      (is (sut/tested-here? nil true nil)))
    (fs/delete-tree tmp)))

(deftest tools-apart-and-except-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root
                       {"resources/propagate.edn" {:projects ["tool" "watcher" "busy" "away"]}})
        tool0 (repo! root remotes "tool" {"deps.edn" {}})
        pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        _ (repo! root
                 remotes
                 "watcher"
                 {"bb.edn" {}
                  "tools/bb.edn" (str ";; its tools\n" (pr-str pin) "\n")})
        busy0 (repo! root remotes "busy" {"bb.edn" pin})
        tool1 (commit! (fs/path root "tool") {"src.clj" "(ns a)"} "change")
        out (propagate root ["tool" "--except" "busy"])]
    (testing "REQ-PPG-004: a pin in the bb.edn of a directory of tools follows"
      (is (str/includes? out ":exit 0") out)
      (is (= tool1
             (get-in (remote-edn remotes "watcher" "main" "tools/bb.edn")
                     [:deps 'com.github.hephaistox/tool :git/sha]))))
    (testing "REQ-PPG-002: only the sha changes, the comments of the file stay"
      (is (= (str ";; its tools\n" (str/replace (pr-str pin) tool0 tool1))
             (git (fs/path remotes "watcher.git") "show" "main:tools/bb.edn"))))
    (testing "REQ-PPG-012: an allowed project that is not on this computer is told"
      (is (str/includes? out "they keep their pins: away")))
    (testing "REQ-PPG-015: the project --except names is left alone"
      (is (= busy0 (remote-sha remotes "busy" "main"))))
    (testing "REQ-PPG-015: a name that is no project is told, nothing is pushed"
      (is (str/includes? (propagate root ["tool" "--except" "bsy"]) ":exit 1")))))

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
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root {"resources/propagate.edn" {:projects ["tool" "core" "opti" "site"]}})
        tool0 (repo! root remotes "tool" {"deps.edn" {}})
        tool-pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        core0 (repo! root remotes "core" {"bb.edn" tool-pin})
        opti0 (repo! root
                     remotes
                     "opti"
                     {"bb.edn" tool-pin
                      "deps.edn" {:deps {'com.github.hephaistox/core {:git/sha core0
                                                                      :hephaistox/dir "../core"}}}})
        site0 (repo! root remotes "site" {"bb.edn" tool-pin})
        tool1 (commit! (fs/path root "tool") {"src.clj" "(ns a)"} "change")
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
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        _ (write-files root
                       {"resources/propagate.edn" {:projects ["tool" "core" "watcher" "opti" "site"]
                                                   :sites ["site"]}})
        tool0 (repo! root remotes "tool" {"deps.edn" {}})
        tool-pin {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
        core0 (repo! root remotes "core" {"bb.edn" tool-pin})
        _ (repo! root remotes "watcher" {"bb.edn" tool-pin})
        opti0 (repo! root
                     remotes
                     "opti"
                     {"bb.edn" tool-pin
                      "deps.edn" {:deps {'com.github.hephaistox/core {:git/sha core0
                                                                      :hephaistox/dir "../core"}}}})
        site0 (repo! root remotes "site" {"bb.edn" tool-pin})
        tool1 (commit! (fs/path root "tool") {"src.clj" "(ns a)"} "change")
        pin #(get-in (remote-edn remotes %1 "main" %2) [:deps %3 :git/sha])]
    (testing "REQ-PPG-019: every project that waits for no other one goes at once, then it stops"
      (let [out (propagate root ["tool"])]
        (is (str/includes? out ":exit 0") out)
        (is (= [tool1 tool1]
               (map #(pin % "bb.edn" 'com.github.hephaistox/tool) ["core" "watcher"])))
        (is (= opti0 (remote-sha remotes "opti" "main")))
        (is (str/includes? out "by the same command: opti"))))
    (testing "REQ-PPG-019: run again, it does the next wave"
      (let [out (propagate root ["tool"])]
        (is (str/includes? out ":exit 0") out)
        (is (= (remote-sha remotes "core" "main")
               (pin "opti" "deps.edn" 'com.github.hephaistox/core)))
        (testing "REQ-PPG-021: a late static site is told, and left as it is"
          (is (str/includes? out "`bb la`: site"))
          (is (= site0 (remote-sha remotes "site" "main"))))))
    (testing "REQ-PPG-021: a static site is not pushed even when named"
      (let [out (propagate root ["tool" "--only" "site"])]
        (is (str/includes? out ":exit 1") out)
        (is (= site0 (remote-sha remotes "site" "main")))))
    (fs/delete-tree tmp)))

(deftest prepare-all-test
  (let [graph {"core" #{"build"}
               "vigie" #{"build"}
               "opti" #{"core"}
               "agora" #{"core"}}
        order ["build" "core" "vigie" "agora" "opti"]]
    (testing "REQ-PPG-020: the projects a same one unlocks are prepared at the same time, after it"
      (let [first-wave (java.util.concurrent.CountDownLatch. 2)
            second-wave (java.util.concurrent.CountDownLatch. 2)
            meet #(do (.countDown %) (.await % 5 java.util.concurrent.TimeUnit/SECONDS))
            results (atom nil)
            out (with-out-str (reset! results (sut/prepare-all
                                               graph
                                               order
                                               true
                                               (fn [repo ups]
                                                 (print (str "<" repo))
                                                 (let [met (case repo
                                                             ("core" "vigie") (meet first-wave)
                                                             ("opti" "agora") (meet second-wave)
                                                             true)]
                                                   (print (str repo ">"))
                                                   [met (set (keys ups))])))))]
        (is (= {"build" [true #{}]
                "core" [true #{"build"}]
                "vigie" [true #{"build"}]
                "opti" [true #{"core"}]
                "agora" [true #{"core"}]}
               @results))
        (is (every? #(str/includes? out (str "<" % % ">")) order)
            "The output of a project is not mixed with the others")))
    (testing "REQ-PPG-020: tested on this computer, they are prepared one after the other"
      (let [busy (atom 0)
            most (atom 0)]
        (sut/prepare-all
         graph
         order
         false
         (fn [_ _] (swap! most max (swap! busy inc)) (Thread/sleep 5) (swap! busy dec)))
        (is (= 1 @most))))))

(deftest configuration-test
  (let [{:keys [projects checks target-branches sites]} (sut/read-config ".")]
    (testing "REQ-PPG-005: every project has the checks its target branch waits for, a library too"
      (is (every? (set projects) (concat (keys checks) (keys target-branches) sites)))
      (is (every? checks projects)))
    (testing "REQ-PPG-005: the branch proposing a commit to main tells the checks where it goes"
      (is (= "ship/propagate-auto_build" (sut/proposal-branch "auto_build" "main")))
      (is (= "propagate/auto_build" (sut/proposal-branch "auto_build" "la"))))))

(deftest deliver-proposals-test
  (let [graph {"core" #{}
               "web" #{"core"}
               "app" #{"web"}
               "opti" #{"core"}
               "late" #{"core" "old"}}
        order ["core" "old" "web" "opti" "late" "app"]
        proposed {:status :proposed
                  :sha "s"
                  :proposal {:target "main"}}
        results (assoc (zipmap order (repeat proposed)) "old" {:status :up-to-date})
        deliver (fn [close!]
                  (let [moved (atom [])
                        res (sut/deliver-proposals
                             graph
                             results
                             order
                             (fn [repo result]
                               (when (close! repo result) (swap! moved conj repo) true)))]
                    [(update-vals res :status) @moved res]))]
    (testing "REQ-PPG-016: each project moves once, after those it depends on"
      (let [[statuses moved] (deliver (constantly true))
            rank (zipmap moved (range))]
        (is (= (assoc (zipmap order (repeat :pushed)) "old" :up-to-date) statuses))
        (is (= 5 (count moved)))
        (is (every? (fn [[r ups]] (every? #(< (rank % -1) (rank r)) ups)) graph))))
    (testing "REQ-PPG-016: the checks are waited for at the same time, not one after the other"
      (let [both (java.util.concurrent.CountDownLatch. 2)
            [statuses] (deliver (fn [repo _]
                                  (or (not (#{"web" "opti"} repo))
                                      (do (.countDown both)
                                          (.await both 5 java.util.concurrent.TimeUnit/SECONDS)))))]
        (is (= [:pushed :pushed] (map statuses ["web" "opti"])))))
    (testing
      "REQ-PPG-007, REQ-PPG-016: a project whose checks fail does not move, nor those depending on it; the others do"
      (let [[statuses moved res]
            (deliver (fn [repo _] (if (= "web" repo) (throw (ex-info "GitHub refuses" {})) true)))]
        (is (= {"core" :pushed
                "old" :up-to-date
                "web" :failed
                "opti" :pushed
                "late" :pushed
                "app" :skipped}
               statuses))
        (is (= #{"core" "opti" "late"} (set moved)))
        (is (= "GitHub refuses" (get-in res ["web" :reason])))
        (is (str/includes? (get-in res ["app" :reason]) "`web` is not delivered"))))
    (testing "REQ-PPG-010: a target that moved meanwhile is told, and the project fails"
      (let [[statuses _ res] (deliver (fn [repo _] (not= "opti" repo)))]
        (is (= :failed (statuses "opti")))
        (is (str/includes? (get-in res ["opti" :reason]) "moved meanwhile"))))))

(deftest shared-files-test
  (testing
    "REQ-PPG-002, REQ-PPG-014: the shared files come from the commit pinned, the versions only the project sets are kept"
    (let [tmp (fs/create-temp-dir)
          root (fs/path tmp "mono")
          remotes (fs/path tmp "remotes")
          versions ".github/tool-versions.env"
          _ (fs/create-dirs root)
          _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
          tool0 (repo! root
                       remotes
                       "tool"
                       {"deps.edn" {}
                        "from.txt" "old"
                        versions "BB_VERSION=1\n"})
          app0 (repo! root
                      remotes
                      "lib_app"
                      {"bb.edn" {:deps {'com.github.hephaistox/tool {:git/sha tool0}}}
                       "ext_src.edn" {'com.github.hephaistox/tool
                                      {:files [versions ["from.txt" "a/to.txt"]]}}
                       versions "BB_VERSION=1\n# Its own\nCHROME_VERSION=7\n"})
          _ (commit! (fs/path root "tool")
                     {"from.txt" "new"
                      versions "BB_VERSION=2\n"}
                     "change")
          out (propagate root ["tool"])
          remote-text #(git (fs/path remotes "lib_app.git") "show" (str "main:" %))]
      (is (str/includes? out ":exit 0") out)
      (is (= "new" (remote-text "a/to.txt")))
      (is (= "BB_VERSION=2\n# Its own\nCHROME_VERSION=7" (remote-text versions)))
      (is (= 1 (count-commits remotes "lib_app" app0 "main"))
          "The pins and the shared files are one commit"))))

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
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
        core0 (repo! root
                     remotes
                     "lib_core"
                     {"deps.edn" {}
                      "src.clj" "(ns a)"})
        web0 (repo! root
                    remotes
                    "lib_web"
                    {"deps.edn" {:deps {'com.github.hephaistox/lib-core {:git/sha core0
                                                                         :hephaistox/dir
                                                                         "../lib_core"}}}})
        core-dir (fs/path root "lib_core")
        untouched? #(and (= %1 (remote-sha remotes "lib_core" "main"))
                         (= web0 (remote-sha remotes "lib_web" "main")))]
    (commit! core-dir {"src.clj" "(ns b)"} "local change")
    (testing "REQ-PPG-011: --dry-run shows the commits and pushes nothing"
      (let [out (propagate root ["lib_core" "--dry-run"])]
        (is (str/includes? out ":exit 0") out)
        (is (str/includes? out "local change"))
        (is (str/includes? out "lib-core "))
        (is (untouched? core0))))
    (testing "REQ-VUE-003: an unknown project is told, with the ones available"
      (let [out (propagate root ["lib_cor"])]
        (is (str/includes? out ":exit 1") out)
        (is (str/includes? out "lib_core, lib_web"))))
    (let [clone (str (fs/path tmp "clone"))
          _ (git "." "clone" "-q" (str (fs/path remotes "lib_core.git")) clone)
          core1 (commit! clone {"src.clj" "(ns c)"} "change from elsewhere")]
      (git clone "push" "-q" "origin" "main")
      (testing
        "REQ-PPG-009, REQ-PPG-012: a local main diverged from the remote is not pushed, its consumers skipped"
        (let [out (propagate root ["lib_core"])]
          (is (str/includes? out ":exit 1") out)
          (is (str/includes? out "has diverged"))
          (is (str/includes? out "`lib_core` is not pushed"))
          (is (str/includes? out "Worktrees kept in"))
          (is (untouched? core1))))
      (testing "REQ-PPG-009: a branch that doesn't rebase is not pushed"
        (git core-dir "branch" "conflict")
        (let [out (propagate root ["lib_core" "--branch" "conflict"])]
          (is (str/includes? out ":exit 1") out)
          (is (str/includes? out "doesn't rebase"))
          (is (untouched? core1)))))))

(deftest repos-read-together-test
  (let [tmp (fs/create-temp-dir)
        root (fs/path tmp "mono")
        remotes (fs/path tmp "remotes")
        _ (fs/create-dirs root)
        names ["lib_a" "lib_b" "lib_c"]
        shas (into {} (for [n names] [n (repo! root remotes n {"deps.edn" {}})]))
        _ (git (fs/path root "lib_c") "remote" "set-url" "origin" (str (fs/path tmp "absent")))
        started (java.util.concurrent.CountDownLatch. (count names))
        together? (atom [])
        errors (atom [])
        sh ship/sh]
    (testing
      "REQ-PPG-017: every remote is asked before any has answered, one not answering is left out"
      (with-redefs [ship/sh (fn [dir & args]
                              (when (= ["git" "fetch"] (take 2 args))
                                (.countDown started)
                                (swap! together? conj
                                  (.await started 5 java.util.concurrent.TimeUnit/SECONDS)))
                              (apply sh dir args))]
        (let [{:keys [projects]
               :as tree}
              (sut/make-tree {:errorln (fn [& msg] (swap! errors conj (str/join " " msg)) nil)}
                             root
                             {}
                             names
                             "lib_a"
                             nil)]
          (is (= [true true true] @together?))
          (is (= (dissoc shas "lib_c") (update-vals projects :base)))
          (is (= ["`lib_c`: no `origin/main`, left out"] @errors))
          (sut/remove-tree tree))))))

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
                  remotes (fs/path tmp "remotes")
                  dep (fn [i sha]
                        {(symbol "com.github.hephaistox" (str "lib-p" i)) {:git/sha sha
                                                                           :hephaistox/dir
                                                                           (str "../lib_p" i)}})
                  names (map #(str "lib_p" %) (range (inc (count projects))))
                  allowed (into #{"lib_p0"}
                                (keep (fn [[n p]] (when (:allowed? p) n)))
                                (map vector (rest names) projects))
                  _ (write-files root {"resources/propagate.edn" {:projects (vec allowed)}})
                  _ (fs/copy ".zprintrc" (fs/path root ".zprintrc"))
                  sha0 (repo! root remotes "lib_p0" {"deps.edn" {}})
                  shas (reduce (fn [shas [i {:keys [takes-previous?]}]]
                                 (let [up (if takes-previous? (dec i) 0)]
                                   (conj shas
                                         (repo! root
                                                remotes
                                                (str "lib_p" i)
                                                {"deps.edn" {:deps (dep up (nth shas up))}}))))
                               [sha0]
                               (map vector (rest (range)) projects))]
              (try (commit! (fs/path root "lib_p0") {"src.clj" "(ns a)"} "change")
                   (doseq [[n {:keys [on-branch? changed?]}] (map vector (rest names) projects)
                           :let [dir (fs/path root n)]]
                     (when on-branch? (git dir "switch" "-q" "-c" "work"))
                     (when changed?
                       (write-files dir
                                    {"deps.edn" "{:deps {}}"
                                     "new.txt" "new"})))
                   (let [state #(mapv (fn [n] (local-state (fs/path root n))) (rest names))
                         before (state)
                         out (propagate root ["lib_p0" "--sequence"])]
                     (and (str/includes? out ":exit 0")
                          (= before (state))
                          (every? (fn [[n sha]]
                                    (or (allowed n) (= sha (remote-sha remotes n "main"))))
                                  (map vector names shas))))
                   (finally (fs/delete-tree tmp))))))]
      (is (:pass? res) (pr-str (:shrunk res))))))
