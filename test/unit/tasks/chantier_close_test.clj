(ns tasks.chantier-close-test
  "`bb chantier close` on a temporary monorepo, its projects being cloned from repositories of the disk."
  (:require
   [auto-build.tasks.ship :as ship]
   [babashka.fs           :as fs]
   [clojure.string        :as str]
   [clojure.test          :refer [deftest is testing]]
   [tasks.chantier        :as chantier]
   [tasks.propagate       :as propagate]))

(defn- git
  [dir & args]
  (let [{:keys [ok? out err]}
        (apply ship/sh dir "git" "-c" "user.name=t" "-c" "user.email=t@example.org" args)]
    (when-not ok? (throw (ex-info err {:args args})))
    out))

(defn- write!
  [text & path]
  (spit (str (doto (apply fs/path path)
               (-> fs/parent
                   fs/create-dirs)))
        text))

(defn- commit!
  [dir text]
  (write! text dir "file")
  (git dir "add" "-A")
  (git dir "commit" "-q" "-m" text))

(defn- monorepo
  "A monorepo with the chantier `file`, of `app`, delivered on `la`, and `core`, on `main`, their branch on GitHub."
  []
  (let [root (str (fs/canonicalize (fs/create-temp-dir)))
        dir (fs/path root "chantiers" "file")]
    (write! (pr-str {:projects ["app" "core"]
                     :target-branches {"app" "la"}})
            root
            propagate/config-file)
    (fs/create-dirs dir)
    (doseq [[repo target] {"app" "la"
                           "core" "main"}
            :let [bare (str (fs/path root "hub" repo))
                  clone (str (fs/path dir repo))]]
      (git root "init" "-q" "--bare" "-b" target bare)
      (git root "clone" "-q" bare clone)
      (git clone "switch" "-q" "-C" target)
      (write! "target\n.env\n.dev-db/\nconf/\n" clone ".gitignore")
      (commit! clone "published")
      (git clone "push" "-q" "origin" target)
      (git clone "switch" "-q" "-c" "file")
      (git clone "branch" "-q" "-D" target)
      (git clone "push" "-q" "-u" "origin" "file"))
    (write! (pr-str {:branch "file"
                     :projects {'com.github.hephaistox/app "app"
                                'com.github.hephaistox/core "core"}})
            dir
            "chantier.edn")
    (write! "notes" dir "CLAUDE.md")
    root))

(defn- run
  [root & args]
  (let [printed (atom [])
        print! (fn [& texts] (swap! printed conj (str/join " " texts)) nil)]
    {:code (with-redefs [chantier/prepare-review! (constantly nil)]
             (chantier/run
              (assoc (zipmap [:title :subtitle :normalln :errorln] (repeat print!)) :uri-str str)
              root
              args))
     :printed (str/join "\n" @printed)}))

(defn- keep!
  "Keeps `path` for `core` in the monorepo, and links it in its clone."
  [root path]
  (write! "KEY=value" root "secrets" "core" path)
  (let [link (fs/path root "chantiers" "file" "core" path)]
    (fs/create-dirs (fs/parent link))
    (fs/create-sym-link link
                        (fs/relativize (fs/parent link) (fs/path root "secrets" "core" path)))))

(defn- clone-of [root & path] (str (apply fs/path root "chantiers" "file" path)))

(defn- branches
  [root repo]
  (set
   (str/split-lines
    (git (str (fs/path root "hub" repo)) "for-each-ref" "--format=%(refname:short)" "refs/heads"))))

(deftest close-test
  (testing
    "REQ-CHA-006: nothing is left to deliver, its directory and its branches on GitHub go, its projects are named"
    (let [root (monorepo)]
      (commit! (clone-of root "app") "delivered")
      (git (clone-of root "app") "push" "-q" "origin" "file" "file:la")
      (write! "" (clone-of root "core" "target") "made")
      (let [{:keys [code printed]} (run root "close" "file")]
        (is (= 0 code) printed)
        (is (str/includes? printed "app, core")))
      (is (not (fs/exists? (clone-of root))))
      (is (= #{"la"} (branches root "app")))
      (is (= #{"main"} (branches root "core")))
      (fs/delete-tree root {:force true})))
  (testing
    "REQ-CHA-014: a link to secrets/ or a development database does not keep it open, and what is linked stays"
    (let [root (monorepo)]
      (run! (partial keep! root) [".env" "conf/a.edn"])
      (write! "x" (clone-of root "core" ".dev-db" "base"))
      (let [{:keys [code printed]} (run root "close" "file")] (is (= 0 code) printed))
      (is (not (fs/exists? (clone-of root))))
      (is (= ["KEY=value" "KEY=value"]
             (map #(slurp (str (fs/path root "secrets" "core" %))) [".env" "conf/a.edn"])))
      (fs/delete-tree root {:force true})))
  (testing "REQ-CHA-006: a branch already deleted on GitHub is no matter"
    (let [root (monorepo)]
      (git (str (fs/path root "hub" "app")) "branch" "-D" "file")
      (is (= 0 (:code (run root "close" "file"))))
      (fs/delete-tree root {:force true}))))

(deftest refusal-test
  (testing "REQ-CHA-014: what is only there is named, and nothing is deleted"
    (doseq [[what change! told]
            [["a commit" #(commit! % "work") "not on main: "]
             ["a commit on another branch"
              (fn [dir]
                (git dir "switch" "-q" "-c" "other")
                (commit! dir "work")
                (git dir "switch" "-q" "file"))
              "not on main: "]
             ["a commit that is on GitHub only"
              (fn [dir]
                (commit! dir "work")
                (git dir "push" "-q" "origin" "file")
                (git dir "reset" "-q" "--hard" "HEAD~1"))
              "not on main: "]
             ["a change" #(write! "x" % "file") "not committed: file"]
             ["a file" #(write! "x" % "été.txt") "not tracked: été.txt"]
             ["a file of settings" #(write! "x" % ".env") "ignored by git: .env"]
             ["a link elsewhere"
              #(fs/create-sym-link (fs/path % ".env") "/elsewhere/.env")
              "ignored by git: .env"]
             ["a file of settings beside a link"
              (fn [dir]
                (keep! (str (fs/path dir "../../..")) "conf/a.edn")
                (write! "x" dir "conf" "b.edn"))
              "ignored by git: conf/"]
             ["a stash" (fn [dir] (write! "x" dir "file") (git dir "stash" "-q")) "stashed: "]
             ["no GitHub" #(git % "remote" "set-url" "origin" "/absent") "GitHub does not answer"]
             ["a note beside the clones" #(write! "x" (fs/parent %) "idées.md") "idées.md"]
             ["a clone missing" #(fs/delete-tree % {:force true}) "not cloned"]]]
      (let [root (monorepo)]
        (change! (clone-of root "core"))
        (let [{:keys [code printed]} (run root "close" "file")]
          (is (= 1 code) what)
          (is (str/includes? printed told) what))
        (is (fs/exists? (clone-of root "app" "file")) what)
        (is (contains? (branches root "app") "file") what)
        (fs/delete-tree root {:force true}))))
  (testing "REQ-CHA-014: there is no option to force it, and an unknown chantier is told"
    (let [root (monorepo)]
      (is (= 2 (:code (run root "close" "file" "--force"))))
      (is (= {:code 1
              :printed "Chantier: close fil\nNo chantier `fil`, those open are: file"}
             (run root "close" "fil")))
      (is (fs/exists? (clone-of root "app")))
      (fs/delete-tree root {:force true}))))
