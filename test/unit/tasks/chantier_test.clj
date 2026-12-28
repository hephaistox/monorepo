(ns tasks.chantier-test
  "`bb chantier` on a temporary monorepo, its projects having tasks that only print."
  (:require
   [auto-build.echo.base :as echo]
   [babashka.fs          :as fs]
   [clojure.string       :as str]
   [clojure.test         :refer [deftest is testing]]
   [tasks.chantier       :as sut]))

(defn- lib [n] (symbol "com.github.hephaistox" n))

(defn- monorepo
  "A monorepo where `app` depends on `auto_core`, and `site` has no task `hello`; `app` fails when `app-fails?`. The task
  writes in `ran` its project, the auto-build it loads, `pinned` or `local`, and its first argument."
  [app-fails? content]
  (let
    [root (str (fs/canonicalize (fs/create-temp-dir)))
     write (fn [text & path]
             (let [f (apply fs/path root path)]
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
    (when content (spit (str (fs/path root "chantier.edn")) (pr-str content)))
    root))

(def content
  {:projects {(lib "app") "app"
              (lib "auto-build") "auto_build"
              (lib "auto-core") "auto_core"
              (lib "site") "site"}})

(defn- run
  "`{:code :printed :ran}` of `bb chantier` with `args` in `root`."
  [root & args]
  (let [printed (atom [])
        print! (fn [& texts] (swap! printed conj (str/join " " texts)) nil)
        code (sut/run {:title print!
                       :normalln print!
                       :errorln print!
                       :uri-str echo/uri-str}
                      root
                      args)
        ran (fs/path root "ran")]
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
    (let [{:keys [code printed ran]} (run (monorepo true content) "--only" "app" "hello")]
      (is (= 1 code))
      (is (= 1 (count ran)))
      (is (str/includes? printed "Failed: app")))))

(deftest refused-test
  (testing "REQ-CHA-003: nothing runs without a chantier, a task or a known project, nor to publish"
    (doseq [[code message content args]
            [[1 "No `chantier.edn`" nil ["hello"]]
             [2 "Which task?" content []]
             [2 "Not in the chantier: agora" content ["--only" "agora" "hello"]]
             [2 "publishes" content ["la"]]]
            :let [res (apply run (monorepo false content) args)]]
      (is (= code (:code res)))
      (is (str/includes? (:printed res) message))
      (is (empty? (:ran res))))))
