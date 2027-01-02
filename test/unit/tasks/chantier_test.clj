(ns tasks.chantier-test
  "`bb chantier` on a temporary monorepo, its projects, in the chantier `file`, having tasks that only print."
  (:require
   [auto-build.echo.base :as echo]
   [babashka.fs          :as fs]
   [babashka.process     :as p]
   [clojure.string       :as str]
   [clojure.test         :refer [deftest is testing]]
   [tasks.chantier       :as sut]
   [tasks.decisions      :as decisions]
   [tasks.la             :as la]
   [tasks.trials         :as trials]))

(defn- lib [n] (symbol "com.github.hephaistox" n))

(defn- monorepo
  "A monorepo with a chantier where `app` depends on `auto_core`, and `site` has no task `hello`; `app` fails when `app-fails?`. The task
  writes in `ran` its project, the auto-build it loads, `pinned` or `local`, and its first argument."
  [app-fails? content]
  (let
    [root (str (fs/canonicalize (fs/create-temp-dir)))
     write (fn [text & path]
             (let [f (apply fs/path root "chantiers" "file" path)]
               (fs/create-dirs (fs/parent f))
               (spit (str f) text)))
     told
     "(spit \"../ran\" (str (babashka.fs/file-name (babashka.fs/cwd)) \" \" (slurp (clojure.java.io/resource \"which\")) \" \" (first *command-line-args*) \"\\n\") :append true)"
     project (fn [n deps tasks]
               (write (pr-str {:deps deps}) n "deps.edn")
               (write "pinned" n "tools" "which")
               (write (str "{:paths [\"tools\"] :tasks {" tasks "}}") n "bb.edn"))]
    (project "app"
             {(lib "auto-core") {:git/sha "abc"
                                 :hephaistox/dir "../auto_core"}}
             (str "told (do "
                  told
                  (when app-fails? " (System/exit 3)")
                  ") hello (apply shell \"bb told\" *command-line-args*)"))
    (project "auto_core" {} (str "hello " told))
    (project "auto_build" {} "")
    (write "local" "auto_build" "src" "which")
    (project "site" {} "")
    (when content (write (pr-str content) "chantier.edn"))
    root))

(def content
  {:projects {(lib "app") "app"
              (lib "auto-build") "auto_build"
              (lib "auto-core") "auto_core"
              (lib "site") "site"}})

(defn- run
  "`{:code :printed :ran}` of `bb chantier` with `task` on the chantier `file` of `root`, and `args`."
  [root & [task & args]]
  (let [printed (atom [])
        print! (fn [& texts] (swap! printed conj (str/join " " texts)) nil)
        code (with-redefs [sut/prepare-review! (constantly nil)]
               (sut/run {:title print!
                         :subtitle print!
                         :normalln print!
                         :errorln print!
                         :uri-str echo/uri-str}
                        root
                        (when task (into [task "file"] args))))
        ran (fs/path root "chantiers" "file" "ran")]
    {:code code
     :printed (str/join "\n" @printed)
     :ran (if (fs/exists? ran) (str/split-lines (slurp (str ran))) [])}))

(deftest run-test
  (testing
    "REQ-CHA-001, REQ-CHA-002: each project after those it depends on, on the local auto-build, the task given its arguments"
    (let [{:keys [code printed ran]} (run (monorepo false content) "hello" "-v")]
      (is (= 0 code))
      (is (= ["auto_core local -v" "app local -v"] ran)
          "even in a task started by a task, the paths of the bb.edn kept")
      (is (str/includes? printed "Without this task: auto_build, site"))))
  (testing "REQ-CHA-002: auto-build out of the chantier, each project keeps the one it pins"
    (is (= ["auto_core pinned " "app pinned "]
           (:ran (run (monorepo false (update content :projects dissoc (lib "auto-build")))
                      "hello")))))
  (testing "REQ-CHA-001: a project alone on demand, and a failure told at the end"
    (let [{:keys [code printed ran]} (run (monorepo true content) "hello" "--only" "app")]
      (is (= 1 code))
      (is (= 1 (count ran)))
      (is (str/includes? printed "Failed: app")))))

(deftest refused-test
  (testing "REQ-CHA-003: nothing runs without a chantier, a task or a known project, nor to publish"
    (doseq [[code message content args]
            [[1 "No chantier `file`, none is open" nil ["hello"]]
             [2 "Which task?" content []]
             [2 "Not in the chantier: agora" content ["hello" "--only" "agora"]]
             [2 "publishes a version" content ["deploy"]]
             [2 "at the root of the monorepo" content ["propagate" "lib" "--only" "site"]]
             [2 "--go" content ["prod" "1.0.0"]]
             [2 "--go" content ["la" "-m" "M"]]]
            :let [res (apply run (monorepo false content) args)]]
      (is (= code (:code res)))
      (is (str/includes? (:printed res) message))
      (is (empty? (:ran res)))))
  (testing "REQ-CHA-003: an unknown chantier is told, with those open"
    (let [printed (atom [])
          root (monorepo false content)]
      (is (= 1 (sut/run {:errorln #(swap! printed conj (str/join " " %&))} root ["hello" "fil"])))
      (is (= ["No chantier `fil`, those open are: file"] @printed)))))

(defn- git
  [dir & args]
  (apply p/shell
         {:dir dir
          :out :string
          :err :string}
         "git"
         args))

(defn- clone-of [root n] (str (fs/path root "chantiers" "file" n)))

(defn- delivering-monorepo
  "A monorepo of git projects, each with its remote and one commit to deliver: `app` depends on `auto_core` and on
  `old`, that has no task `la`, only when `old?`; `other` on `auto_core`; `site` is a static site; the monorepo itself has
  one too. The task `la` writes in `ran` its project and its arguments, but the file for its push, tells there the commit
  `<project>-sha`, and fails in `failing`; that of `slow` first waits for `app` to start, and that of `app` never ends
  by itself when `endless?`. The chantier has the `branch`."
  [{:keys [old? failing slow endless? site? branch]}]
  (let
    [root (str (fs/canonicalize (fs/create-temp-dir)))
     chantier (fs/path root "chantiers" "file")
     project
     (fn [n deps la?]
       (let
         [dir (str (fs/path chantier n))
          remote (str (fs/path root "remotes" n))
          told
          (fn [task fails?]
            (list 'let
                  '[[args [_ file]] (split-with (complement #{"--pushed"}) *command-line-args*)]
                  (list 'spit
                        "../ran"
                        (list 'str (str task " " n " ") '(clojure.string/join " " args) "\n")
                        :append true)
                  (when-not (and fails? (not= n slow))
                    (list 'when 'file (list 'spit 'file (str n "-sha"))))
                  (when (= n slow)
                    '(loop
                      [n 0]
                      (when-not
                       (clojure.string/includes? (slurp "../ran") "la app")
                       (when (< 200 n) (System/exit 1))
                       (Thread/sleep 100)
                       (recur (inc n)))))
                  (when (and endless? (= n "app")) '(Thread/sleep 60000))
                  (when (and (= n "site") (not fails?))
                    '(babashka.process/shell "git push -q origin HEAD:la"))
                  (when fails? '(System/exit 1))))]
         (fs/create-dirs dir)
         (fs/create-dirs remote)
         (git remote "init" "-q" "--bare" "-b" "main")
         (git dir "init" "-q" "-b" "main")
         (git dir "config" "user.name" "t")
         (git dir "config" "user.email" "t@t")
         (git dir "remote" "add" "origin" remote)
         (git dir "commit" "-q" "--allow-empty" "-m" "init")
         (git dir "push" "-q" "origin" "main")
         (spit (str (fs/path dir "deps.edn"))
               (pr-str {:deps (into {}
                                    (for [d deps]
                                      [(lib d)
                                       {:git/sha "abc"
                                        :hephaistox/dir (str "../" (str/replace d "-" "_"))}]))}))
         (spit (str (fs/path dir "bb.edn"))
               (pr-str {:tasks (cond-> {'test (told "test" false)}
                                 la? (assoc 'la (told "la" (= n failing))))}))
         (git dir "add" "-A")
         (git dir "commit" "-q" "-m" (str "Work of " n))))]
    (project "auto_core" [] true)
    (project "app"
             (cond-> ["auto-core"]
               old? (conj "old"))
             true)
    (project "other" ["auto-core"] true)
    (project "socle" [] true)
    (when old? (project "old" [] false))
    (when site?
      (project "site" ["auto-core"] true)
      (git (clone-of root "site") "push" "-q" "origin" "main~:refs/heads/la")
      (git (clone-of root "site") "branch" "-q" "-M" "la"))
    (spit (str (fs/path root "projects.edn"))
          (pr-str {:sites ["site"]
                   :target-branches {"site" "la"}
                   :local-addresses {"site" "http://localhost:1"}}))
    (project "monorepo" [] true)
    (spit (str (fs/path chantier "chantier.edn"))
          (pr-str {:branch branch
                   :projects (cond-> {(lib "app") "app"
                                      (lib "auto-core") "auto_core"
                                      (lib "other") "other"
                                      (lib "monorepo") "monorepo"}
                               old? (assoc (lib "old") "old")
                               site? (assoc (lib "site") "site"))
                   :socle "socle"}))
    root))

(defn- la
  "[[run]] of `bb chantier la`, with what was downloaded, in `:fetched`."
  [root & args]
  (let [fetched (atom [])]
    (with-redefs [la/fetch-lib! (fn [l _] (swap! fetched conj (name l)))
                  la/poll-ms 20
                  trials/terminal? (constantly false)]
      (assoc (apply run root (concat args)) :fetched @fetched))))

(defn- delivered
  "The projects whose task `la` ran, in order."
  [{:keys [ran]}]
  (keep #(second (re-find #"^la (\S+)" %)) ran))

(deftest la-test
  (testing "REQ-CHA-004: what would be delivered is told, nothing runs before the agreement"
    (let [root (delivering-monorepo {:site? true})
          {:keys [code printed ran]} (la root "la")]
      (is (= 0 code))
      (is (empty? ran))
      (is (str/includes? printed "Work of app"))
      (is (str/includes? printed "Work of site"))
      (is (str/includes? printed "Work of monorepo"))
      (is (not (str/includes? printed "Not delivered")))
      (is (str/includes? printed "bb chantier la file --go"))))
  (testing
    "REQ-CHA-005: the socle, then each as soon as those it depends on are pushed, by its own `bb la` on their commits, the monorepo the last"
    (let [root (delivering-monorepo {:site? true})
          {:keys [code printed ran fetched]
           :as res}
          (la root "la" "--go")]
      (is (= 0 code) printed)
      (is (not-any? #(str/starts-with? % "test ") ran) "`bb la` and GitHub test them")
      (is (= ["socle" "auto_core"] (take 2 (delivered res))))
      (is (= #{"app" "other" "site"} (set (take 3 (drop 2 (delivered res))))))
      (is (= "la monorepo --keep --pins" (last ran)) "it delivers them before itself")
      (is (str/includes? printed "site - http://localhost:1") "REQ-CHA-024: not tried, no failure")
      (is (str/includes? printed "Once tried and agreed, `bb chantier prod file`: site"))
      (is (some #{"la socle --keep"} ran) "the socle keeps its pins")
      (is (some #{(str "la app --keep --pins --pin " (lib "auto-core") "=auto_core-sha")} ran))
      (is (= ["auto-core"] fetched) "the one others pin, before they do")
      (is (str/includes? printed "All is delivered"))))
  (testing "REQ-CHA-005: a project leaves while GitHub checks the one it depends on"
    ;; `bb` gives the monorepo as `.`, a relative path
    (let [root (str (fs/relativize (fs/cwd) (delivering-monorepo {:slow "auto_core"})))]
      (is (= 0 (:code (la root "la" "--go"))) "auto_core only ends once app has started")))
  (testing "REQ-CHA-005: a socle without a commit is not delivered"
    (let [root (delivering-monorepo {})]
      (git (clone-of root "socle") "push" "-q" "origin" "main")
      (is (= #{"auto_core" "app" "other" "monorepo"} (set (delivered (la root "la" "--go"))))))))

(deftest la-root-test
  (testing "REQ-CHA-009: a change of the monorepo not committed holds the delivery back"
    (let [root (delivering-monorepo {})]
      (spit (str (fs/path (clone-of root "monorepo") "new.txt")) "")
      (let [{:keys [code printed ran]} (la root "la" "--go")]
        (is (= 1 code))
        (is (empty? ran))
        (is (str/includes? printed "Changes not committed, nothing is delivered: monorepo")))))
  (testing "REQ-CHA-009: the monorepo can fail, or be delivered, alone"
    (let [root (delivering-monorepo {:failing "monorepo"})
          {:keys [code printed]} (la root "la" "--go")]
      (is (= 1 code))
      (is (str/includes? printed "Failed: monorepo")))
    (is (= ["monorepo"] (delivered (la (delivering-monorepo {}) "la" "--only" "monorepo" "--go")))))
  (testing
    "REQ-CHA-009: its tasks are run as those of a project, the last, and only when it is in the chantier"
    (is (= "test monorepo " (str (last (:ran (run (delivering-monorepo {}) "test"))))))
    (is (not-any? #(str/includes? % "monorepo") (:ran (run (monorepo false content) "hello"))))))

(deftest branch-test
  (let [names ["app" "auto_core" "other" "socle"]
        dir-of clone-of
        switch! (fn [root branch names]
                  (doseq [n names] (git (dir-of root n) "switch" "-q" "-c" branch)))]
    (testing
      "REQ-CHA-008: a clone left on another branch is told by any task, and holds the delivery back"
      (let [root (delivering-monorepo {})]
        (switch! root "demo" ["other"])
        (let [{:keys [code printed]} (run root "test")]
          (is (= 0 code) "the task runs all the same")
          (is (str/includes? printed "other - on `demo`, not on `main`"))
          (is (not (str/includes? printed "app - "))))
        (fs/delete (clone-of root "ran"))
        (let [{:keys [code printed ran]} (la root "la" "--go")]
          (is (= 1 code))
          (is (empty? ran))
          (is (str/includes? printed "nothing is delivered")))
        (is (= 0 (:code (la root "la" "--only" "auto_core" "--go")))
            "the others are not held back")))
    (testing "REQ-CHA-008: all on the branch of the chantier, it is delivered"
      (let [root (delivering-monorepo {:branch "menu"})]
        (switch! root "menu" (conj names "monorepo"))
        (let [{:keys [code printed]
               :as res}
              (la root "la" "--go")]
          (is (= 0 code) printed)
          (is (= (set (conj names "monorepo")) (set (delivered res)))))))
    (testing
      "REQ-CHA-008: on its own branch, a clone must have nothing to deliver, which would leave with the chantier"
      (let [root (delivering-monorepo {:branch "menu"})]
        (switch! root "menu" (conj names "monorepo"))
        (git (dir-of root "socle") "switch" "-q" "main")
        (is (str/includes? (:printed (la root "la"))
                           "socle - commits to deliver on `main`, to move to `menu`"))
        (git (dir-of root "socle") "push" "-q" "origin" "main")
        (is (= 0 (:code (la root "la"))))))
    (testing "REQ-CHA-008: neither is a clone on no branch"
      (let [root (delivering-monorepo {})]
        (git (dir-of root "app") "switch" "-q" "--detach")
        (is (str/includes? (:printed (la root "la")) "app - on no branch"))))))

(deftest la-stopped-test
  (testing "REQ-CHA-005: those depending on a failure are not delivered, the others are"
    (let [root (delivering-monorepo {:failing "auto_core"})
          {:keys [code printed]
           :as res}
          (la root "la" "--go")]
      (is (= 1 code))
      (is (= ["socle" "auto_core" "monorepo"] (delivered res)))
      (is (str/includes? printed "Not delivered, one they depend on failed: app, other"))))
  (testing "REQ-CHA-005: a project already leaving is stopped when one it depends on fails"
    (let [{:keys [code printed]} (la (delivering-monorepo {:failing "auto_core"
                                                           :slow "auto_core"
                                                           :endless? true})
                                     "la"
                                     "--go")]
      (is (= 1 code))
      (is (str/includes? printed "app - stopped, one it depends on failed"))
      (is (str/includes? printed "Failed: auto_core"))))
  (testing "REQ-CHA-005: a static site that fails is told"
    (let [root (delivering-monorepo {:site? true
                                     :failing "site"})
          {:keys [code printed]} (la root "la" "--go")]
      (is (= 1 code))
      (is (str/includes? printed "Failed: site"))))
  (testing "REQ-CHA-005: a project without `la` holds back those depending on it only"
    (let [root (delivering-monorepo {:old? true})
          {:keys [code printed]
           :as res}
          (la root "la" "--go")]
      (is (= 0 code))
      (is (= ["socle" "auto_core" "other" "monorepo"] (delivered res)))
      (is (str/includes? printed "Not delivered: app - waits for old"))))
  (testing "REQ-CHA-004: nothing is delivered with a change not committed"
    (let [root (delivering-monorepo {})]
      (spit (str (fs/path (clone-of root "app") "new.txt")) "")
      (let [{:keys [code printed ran]} (la root "la" "--go")]
        (is (= 1 code))
        (is (empty? ran))
        (is (str/includes? printed "Changes not committed, nothing is delivered: app")))))
  (testing "REQ-CHA-005: some projects only"
    (let [root (delivering-monorepo {})
          res (la root "la" "--only" "auto_core" "--go")]
      (is (= 0 (:code res)))
      (is (= ["auto_core"] (delivered res))))))

(deftest la-rules-test
  (let [commit (fn [root n file text]
                 (let [dir (clone-of root n)]
                   (fs/create-dirs (fs/parent (fs/path dir file)))
                   (spit (str (fs/path dir file)) text)
                   (git dir "add" "-A")
                   (git dir "commit" "-q" "-m" "rules")))
        with-rule
        (fn [classified]
          (let [root (delivering-monorepo {})]
            (commit
             root
             "socle"
             "socle_all.sysreq"
             "// Inclut : rien\n  REQ-AAA-001 \"T\" : ubiquitous\n    \"T\"\n    priority must\n")
            (commit root
                    "app"
                    "specs/socle.edn"
                    (pr-str {:adopte ["socle_all.sysreq"]
                             :exigences {"socle_all.sysreq" classified}}))
            root))]
    (testing
      "REQ-CHA-022: a rule not classified is told before the agreement, and nothing is delivered"
      (doseq [args [["la"] ["la" "--go"]]
              :let [{:keys [code printed ran]} (apply la (with-rule {}) args)]]
        (is (= 1 code))
        (is (empty? ran))
        (is (str/includes? printed "REQ-AAA-001 - in app"))))
    (testing "REQ-CHA-022: the others can leave without the socle"
      (let [res (la (with-rule {}) "la" "--only" "app" "--go")]
        (is (= 0 (:code res)))
        (is (= ["app"] (delivered res)))))
    (testing "REQ-CHA-022: once classified, the socle leaves, the first"
      (let [res (la (with-rule {"REQ-AAA-001" {:statut :tenue}}) "la" "--go")]
        (is (= 0 (:code res)))
        (is (= "socle" (first (delivered res))))))))

(defn- tried-monorepo
  "A monorepo where the application `app` has a commit on `la`, the static site `site` too, and the
  application `same` nothing new; `lib` is a library. The task `prod` writes in `ran` its project, and fails in
  `failing`."
  [failing]
  (let [root (str (fs/canonicalize (fs/create-temp-dir)))]
    (doseq [n ["app" "lib" "same" "site"]
            :let [dir (clone-of root n)
                  remote (str (fs/path root "remotes" n))]]
      (run! fs/create-dirs [dir remote])
      (git remote "init" "-q" "--bare" "-b" "main")
      (git dir "init" "-q" "-b" "main")
      (git dir "config" "user.name" "t")
      (git dir "config" "user.email" "t@t")
      (git dir "remote" "add" "origin" remote)
      (spit (str (fs/path dir "bb.edn"))
            (pr-str {:tasks {'prod (list 'do
                                         (list 'spit "../ran" (str "prod " n "\n") :append true)
                                         (when (= n failing) '(System/exit 1)))}}))
      (git dir "add" "-A")
      (git dir "commit" "-q" "-m" "init")
      (git dir "push" "-q" "origin" "main" "main:la")
      (when (#{"app" "site"} n)
        (git dir "commit" "-q" "--allow-empty" "-m" (str "Work of " n))
        (git dir "push" "-q" "origin" "main:la")))
    (spit (str (fs/path root "projects.edn"))
          (pr-str {:sites ["site"]
                   :target-branches {"app" "la"
                                     "same" "la"
                                     "site" "la"}}))
    (spit (clone-of root "chantier.edn")
          (pr-str {:projects (into {} (map (juxt lib identity)) ["app" "lib" "same" "site"])}))
    root))

(deftest prod-test
  (testing "REQ-CHA-007: what production would get is told, nothing runs before the agreement"
    (let [{:keys [code printed ran]} (run (tried-monorepo nil) "prod")]
      (is (= 0 code))
      (is (empty? ran))
      (is (str/includes? printed "Work of app"))
      (is (str/includes? printed "Work of site"))
      (is (str/includes? printed "in the directory of each: lib"))
      (is (str/includes? printed "bb chantier prod file --go"))))
  (testing "REQ-CHA-007: once agreed, each by its own `bb prod`"
    (let [{:keys [code ran]} (run (tried-monorepo nil) "prod" "--go")]
      (is (= 0 code))
      (is (= #{"prod app" "prod site"} (set ran)) "neither the library, nor what has nothing new")))
  (testing "REQ-CHA-007: only the projects named, a deployment to resume included"
    (is (= ["prod same"] (:ran (run (tried-monorepo nil) "prod" "--only" "same" "--go")))))
  (testing "REQ-CHA-007: a failure does not stop the others, and is told"
    (let [{:keys [code printed ran]} (run (tried-monorepo "app") "prod" "--go")]
      (is (= 1 code))
      (is (= 2 (count ran)))
      (is (str/includes? printed "In production: site"))
      (is (str/includes? printed "app - failed")))))

(deftest review-test
  (let [run (fn [code args decide]
              (let [asked (atom [])
                    printed (atom [])
                    say #(swap! printed conj (str/join " " %&))]
                (with-redefs [sut/run-command (constantly code)
                              decisions/run (fn [printers root args]
                                              (swap! asked conj [root args])
                                              ((:normalln printers) "a detail")
                                              (decide))]
                  [(sut/run {:title say
                             :normalln say
                             :errorln say}
                            "root"
                            args)
                   @asked
                   (str/join "\n" @printed)])))]
    (testing
      "REQ-DEC-017 the review is prepared once a chantier is opened, completed, closed or delivered"
      (doseq [args
              [["open" "file" "lib"] ["add" "file" "lib"] ["close" "file"] ["la" "file" "--go"]]]
        (let [[code asked printed] (run 0 args (constantly 0))]
          (is (= [0 [["root" []]]] [code asked]) args)
          (is (str/includes? printed "ask Claude"))
          (is (not (str/includes? printed "a detail"))))))
    (testing "REQ-DEC-017 nothing when it failed, or when nothing changed"
      (is (= [1 []] (take 2 (run 1 ["open" "file"] (constantly 0)))))
      (doseq [args [["la" "file"] ["test" "file"] ["list"]]]
        (is (= [0 []] (take 2 (run 0 args (constantly 0)))) args)))
    (testing "REQ-DEC-017 a failure is told, and the command still succeeds"
      (doseq [decide [(constantly 1) #(throw (ex-info "no network" {}))]]
        (let [[code _ printed] (run 0 ["close" "file"] decide)]
          (is (= 0 code))
          (is (str/includes? printed "Not prepared")))))))
