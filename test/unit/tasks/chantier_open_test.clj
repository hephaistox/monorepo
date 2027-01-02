(ns tasks.chantier-open-test
  "`bb chantier open` and `add` on a temporary monorepo, without any clone, its projects being cloned from repositories of the disk. Only
  GitHub is replaced."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [auto-build.tasks.ship       :as ship]
   [babashka.fs                 :as fs]
   [babashka.process            :as p]
   [clojure.string              :as str]
   [clojure.test                :refer [deftest is testing]]
   [tasks.chantier-open         :as sut]
   [tasks.clones                :as clones]
   [tasks.issues                :as issues]
   [tasks.propagate             :as propagate]))

(defn- git
  [dir & args]
  (let [{:keys [ok? out err]}
        (apply ship/sh dir "git" "-c" "user.name=t" "-c" "user.email=t@example.org" args)]
    (when-not ok? (throw (ex-info err {:args args})))
    out))

(defn- commit!
  [dir text]
  (spit (str (fs/path dir "file")) text)
  (git dir "add" "-A")
  (git dir "commit" "-q" "-m" text)
  (git dir "rev-parse" "HEAD"))

(defn- project!
  "The bare repository `repository` of `hub`, as on GitHub, with the commit `published` on `target`."
  [hub repository target]
  (let [bare (str (fs/path hub (str repository ".git")))
        work (str (fs/path hub (str repository "-work")))]
    (git hub "init" "-q" "--bare" "-b" target bare)
    (git hub "clone" "-q" bare work)
    (git work "checkout" "-q" "-B" target)
    (let [published (commit! work "published")]
      (git work "push" "-q" "origin" target)
      {:bare bare
       :published published})))

(defn- monorepo
  []
  (let [root (str (fs/canonicalize (fs/create-temp-dir)))
        hub (str (fs/canonicalize (fs/create-temp-dir)))]
    (git root "init" "-q")
    (spit (str (doto (fs/path root propagate/config-file)
                 (-> fs/parent
                     fs/create-dirs)))
          (pr-str {:projects ["auto_sim" "agora"]
                   :target-branches {"agora" "la"}}))
    {:root root
     :hub hub
     :sim (project! hub "auto-sim" "main")
     :agora (project! hub "agora" "la")
     :socle (project! hub "auto-socle" "main")
     :monorepo (project! hub "monorepo" "main")}))

(def known-issues
  {["hephaistox" "auto-sim" 12] {:id "I12"
                                 :title "Une file"
                                 :state "OPEN"
                                 :url "https://github.com/hephaistox/auto-sim/issues/12"}
   ["hephaistox" "agora" 3] {:id "I3"
                             :title "Un écran"
                             :state "OPEN"
                             :url "https://github.com/hephaistox/agora/issues/3"}
   ["hephaistox" "agora" 4] {:id "I4"
                             :title "Finie"
                             :state "CLOSED"
                             :url "https://github.com/hephaistox/agora/issues/4"}})

(defn- run
  "`{:code :printed :linked :started :marked}` of `bb chantier` with `args`, the branches of `refusing` not being created by GitHub."
  [{:keys [root hub]} refusing & [command & args]]
  (let [printed (atom [])
        linked (atom {})
        started (atom [])
        marked (atom {})
        print! (fn [& texts] (swap! printed conj (str/join " " texts)) nil)
        address #(str (fs/path hub (str % ".git")))
        code (sut/run {:title print!
                       :normalln print!
                       :errorln print!
                       :uri-str str}
                      root
                      command
                      args
                      {:address address
                       :ask-issue (fn [_ issue] (known-issues issue))
                       :create-linked! (fn [_ {:keys [repo repository branch sha issue-id]}]
                                         (when-not (refusing repo)
                                           (git (address repository) "branch" branch sha)
                                           (swap! linked assoc repo issue-id)
                                           true))
                       ;; as GitHub: an issue that is not in its project yet has no status to change
                       :start! (fn [_ _ issues] (swap! started into (filter @marked issues)))
                       :mark! (fn [_ _ chantiers] (swap! marked merge chantiers))})]
    {:code code
     :printed (str/join "\n" @printed)
     :linked @linked
     :started @started
     :marked @marked}))

(defn- clone [{:keys [root]} & path] (str (apply fs/path root clones/directory path)))

(defn- declared
  "What auto-build reads of the chantier of the clone in `dir`, also when a delivery runs these tests out of any chantier."
  [dir]
  (build-chantier/read-file (str (fs/path (fs/parent dir) build-chantier/filename))))

(defn- branches
  [dir]
  (set (str/split-lines (git dir "for-each-ref" "--format=%(refname:short)" "refs/heads"))))

(deftest parse-test
  (testing "REQ-CHA-015: an issue, by its number or its address"
    (is (= ["hephaistox" "auto-sim" 12]
           (issues/parse-issue "auto-sim#12")
           (issues/parse-issue "hephaistox/auto-sim#12")
           (issues/parse-issue "https://github.com/hephaistox/auto-sim/issues/12#issuecomment-1")))
    (is (every? nil?
                (map issues/parse-issue
                     [nil "12" "#12" "auto-sim" "https://github.com/a/b/pull/1"]))))
  (testing "the issues are given anywhere"
    (is (= {:chantier "file"
            :projects ["auto_sim" "agora"]
            :issues ["auto-sim#12" "agora#3"]
            :alone? true}
           (sut/parse-args
            ["file" "-i" "auto-sim#12" "auto_sim" "agora" "--alone" "--issue" "agora#3" "agora"]))))
  (testing "REQ-CHA-013: a name is the one of a directory and of a branch"
    (is (every? nil? (map sut/name-refusal ["file" "44-dossiers" "été_2" "v1.2"])))
    (is (every? string?
                (map sut/name-refusal
                     [nil "" "a/b" "-x" "a b" "a..b" "a." "a.lock" "." ".." "~"])))))

(deftest open-test
  (let [{:keys [sim agora]
         :as monorepo}
        (monorepo)
        {:keys [code printed linked started marked]} (run monorepo
                                                          #{}
                                                          "open"
                                                          "file" "auto-sim"
                                                          "agora" "auto-socle"
                                                          "-i" "agora#3"
                                                          "-i" "auto-sim#12")]
    (is (= 0 code) printed)
    (testing "REQ-CHA-010: each project on the branch of the chantier, from what GitHub has last"
      (doseq [[repo {:keys [published bare]}] {"auto_sim" sim
                                               "agora" agora}
              :let [dir (clone monorepo "file" repo)]]
        (is (= "file" (git dir "branch" "--show-current")))
        (is (= published (git dir "rev-parse" "HEAD")))
        (is (= "origin/file" (git dir "rev-parse" "--abbrev-ref" "@{u}")))
        (is (= "published" (slurp (str (fs/path dir "file")))) "the files are there")
        (is (= bare (git dir "remote" "get-url" "origin")))))
    (testing "REQ-VUE-008: no clone is needed at the root, nor left there"
      (is (= #{"file"} (branches (clone monorepo "file" "auto_sim"))))
      (is (= #{".git" "projects.edn" "chantiers"}
             (set (map (comp str fs/file-name) (fs/list-dir (:root monorepo)))))))
    (testing "REQ-CHA-010: declared for auto-build, the socle apart"
      (let [{:keys [projects socle branch]} (declared (clone monorepo "file" "auto_sim"))]
        (is (= "file" branch))
        (is (= (clone monorepo "file" "auto-socle") socle))
        (is (= {'com.github.hephaistox/auto-sim (clone monorepo "file" "auto_sim")
                'com.github.hephaistox/agora (clone monorepo "file" "agora")}
               projects))))
    (testing
      "REQ-CHA-015: each branch linked to the issue of its project, else to the first one; all are started, once in the project of GitHub"
      (is (= {"auto_sim" "I12"
              "agora" "I3"
              "auto-socle" "I3"}
             linked))
      (is (= #{["hephaistox" "agora" 3] ["hephaistox" "auto-sim" 12]} (set started))))
    (testing "REQ-CHA-017: its name is given to its issues"
      (is (= {["hephaistox" "agora" 3] "file"
              ["hephaistox" "auto-sim" 12] "file"}
             marked)))
    (testing
      "REQ-CHA-016: run from its directory, a command is about this chantier, its arguments and its failure kept"
      (let [root (:root monorepo)]
        (spit (str (fs/path root "bb.edn"))
              (pr-str {:tasks {'chantier
                               '(do (println (vec *command-line-args*)) (System/exit 3))}}))
        (doseq [[args told] {["la" "--only" "agora" "--go"] "[la file --only agora --go]"
                             ["add" "landing"] "[add file landing]"
                             ;; REQ-CHA-003: refused by the monorepo, not by bb
                             ["propagate" "lib"] "[propagate file lib]"}
                :let [{:keys [exit out]} (apply p/shell
                                                {:dir (clone monorepo "file")
                                                 :out :string
                                                 :err :string
                                                 :continue true}
                                                "bb"
                                                args)]]
          (is (= 3 exit))
          (is (str/includes? out told)))
        (fs/delete (fs/path root "bb.edn"))))
    (testing "REQ-CHA-010, REQ-CHA-015: what Claude is told"
      (let [text (slurp (clone monorepo "file" "CLAUDE.md"))]
        (is (every? (partial str/includes? text)
                    ["# Chantier file"
                     "- `auto_sim`\n- `agora`\n- `auto-socle`"
                     "- [agora#3](https://github.com/hephaistox/agora/issues/3) Un écran"
                     "Le but, les limites et les décisions sont dans les issues"]))
        (is (not (str/includes? text "remplir")) "nothing is left to write here")))
    (testing
      "REQ-CHA-021: Emacs is told to start the REPL by the command of the chantier, unseen by git"
      (let [command (clone monorepo "file" "clojure")
            dir (clone monorepo "file" "auto_sim")]
        (is (fs/executable? command))
        (is (str/includes? (slurp (str (fs/path dir sut/emacs-file)))
                           (str "(cider-clojure-cli-command . " (pr-str command) ")")))
        (is (= "" (git dir "status" "--porcelain")))))
    (testing "the same project in another chantier, on its own branch"
      (is (= 0 (:code (run monorepo #{} "open" "autre" "auto_sim" "-i" "auto-sim#12"))))
      (is (= #{"autre"} (branches (clone monorepo "autre" "auto_sim"))))
      (is (= #{"file"} (branches (clone monorepo "file" "auto_sim")))))
    (testing "REQ-CHA-009: the monorepo is in a chantier as a project is"
      (let [{:keys [code printed linked]}
            (run monorepo #{} "open" "outils" "monorepo" "-i" "auto-sim#12")
            dir (clone monorepo "outils" "monorepo")]
        (is (= 0 code) printed)
        (is (= {"monorepo" "I12"} linked))
        (is (= "outils" (git dir "branch" "--show-current")))
        (is (= {'com.github.hephaistox/monorepo dir} (:projects (declared dir))))))))

(deftest dependents-test
  (let [{:keys [root hub]
         :as monorepo}
        (monorepo)
        _ (project! hub "auto-core" "main")
        _ (project! hub "other" "main")
        write! (fn [repository target file content]
                 (let [work (str (fs/path hub (str repository "-work")))]
                   (spit (str (fs/path work file)) (pr-str content))
                   (commit! work file)
                   (git work "push" "-q" "origin" target)))
        config {:projects ["auto_core" "auto_sim" "agora" "other"]
                :shared ["auto_core" "auto-socle"]
                :target-branches {"agora" "la"}}
        open (fn [& args]
               (with-redefs [clones/address #(str (fs/path hub (str % ".git")))]
                 (apply run monorepo #{} args)))
        in (fn [chantier]
             (set (keep #(when (fs/directory? %) (str (fs/file-name %)))
                        (fs/list-dir (clone monorepo chantier)))))]
    (spit (str (fs/path root propagate/config-file)) (pr-str config))
    ;; auto_sim pins auto_core, and agora copies a file of auto_sim
    (write! "auto-sim" "main"
            "deps.edn" {:deps {'com.github.hephaistox/auto-core {:git/sha "0000000000"}}})
    (write! "agora" "la" "ext_src.edn" {'com.github.hephaistox/auto-sim {:files ["file"]}})
    (testing
      "REQ-CHA-020: those depending on a shared project come with it, indirectly too, and are named"
      (let [{:keys [code printed]} (open "open" "tous" "auto_core" "-i" "auto-sim#12")]
        (is (= 0 code) printed)
        (is (= #{"auto_core" "auto_sim" "agora"} (in "tous")))
        (is (str/includes? printed "Depending on auto_core, added too: agora, auto_sim"))))
    (testing "REQ-CHA-020: not with `--alone`, nor for a project that is not shared"
      (is (= 0 (:code (open "open" "seul" "auto_core" "--alone" "-i" "auto-sim#12"))))
      (is (= #{"auto_core"} (in "seul")))
      (is (= 0 (:code (open "open" "sim" "auto_sim" "-i" "auto-sim#12"))))
      (is (= #{"auto_sim"} (in "sim"))))
    (testing "REQ-CHA-020: added to a chantier, those already there are left"
      (is (= 0 (:code (open "add" "sim" "auto_core"))))
      (is (= #{"auto_core" "auto_sim" "agora"} (in "sim"))))
    (testing "REQ-CHA-020: every project follows the rules of the socle"
      (is (= 0 (:code (open "open" "regles" "auto-socle" "-i" "auto-sim#12"))))
      (is (= #{"auto-socle" "auto_core" "auto_sim" "agora" "other" "monorepo"} (in "regles"))))
    (testing "REQ-CHA-013: one that can't be read may depend on it: nothing is created"
      (fs/delete-tree (fs/path hub "other.git"))
      (let [{:keys [code printed]} (open "open" "manque" "auto_core" "-i" "auto-sim#12")]
        (is (= 1 code))
        (is (str/includes? printed "Not read on GitHub, they may depend on it: other"))
        (is (not (fs/exists? (clone monorepo "manque"))))))))

(deftest add-test
  (let [{:keys [sim]
         :as monorepo}
        (monorepo)
        _ (run monorepo #{} "open" "file" "auto_sim" "-i" "auto-sim#12")
        notes (clone monorepo "file" "CLAUDE.md")
        mine (str (slurp notes) "\n## Notes\n\nUne file, ce qui sera vrai\n")
        _ (spit notes mine)
        dir (clone monorepo "file" "auto_sim")
        _ (commit! dir "work under way")
        work (git dir "rev-parse" "HEAD")]
    (testing
      "REQ-CHA-011, REQ-CHA-015: cloned as at the opening, for the issue of the chantier when none is given"
      (let [{:keys [code printed linked started]} (run monorepo #{} "add" "file" "agora")]
        (is (= 0 code) printed)
        (is (= {"agora" "I12"} linked))
        (is (= [["hephaistox" "auto-sim" 12]] started))
        (is (= "file" (git (clone monorepo "file" "agora") "branch" "--show-current")))
        (is (= #{'com.github.hephaistox/auto-sim 'com.github.hephaistox/agora}
               (set (keys (:projects (declared dir))))))))
    (testing "REQ-CHA-011: the others are left alone, and what was written too"
      (is (= work (git dir "rev-parse" "HEAD")))
      (is (str/includes? (slurp notes) "Une file, ce qui sera vrai"))
      (is (str/includes? (slurp notes) "- `auto_sim`\n- `agora`\n\n## Notes")))
    (testing "REQ-CHA-015: an issue given with the project is written with the others"
      (is (= {"auto-socle" "I12"}
             (:linked (run monorepo #{} "add" "file" "auto-socle" "-i" "agora#3"))))
      (is (= ["https://github.com/hephaistox/auto-sim/issues/12"
              "https://github.com/hephaistox/agora/issues/3"]
             (issues/written-issues (slurp notes))))
      (is (= "auto-socle" (str (fs/file-name (:socle (declared dir)))))))
    (testing "REQ-CHA-013: already there, or no such chantier"
      (doseq [[args why] {["file" "auto-sim"] "Already in the chantier: auto_sim"
                          ["absent" "auto-sim"] "No chantier `absent`"}
              :let [{:keys [code printed]} (apply run monorepo #{} "add" args)]]
        (is (= 1 code))
        (is (str/includes? printed why))))
    (is (some? sim))))

(deftest secrets-test
  (let [{:keys [root hub]
         :as monorepo}
        (monorepo)
        work (str (fs/path hub "agora-work"))
        keep! (fn [repo path]
                (let [file (fs/path root "secrets" repo path)]
                  (fs/create-dirs (fs/parent file))
                  (spit (str file) "KEY=hidden")))]
    (spit (str (fs/path work ".gitignore")) ".env\nconf/\n")
    (commit! work "settings ignored")
    (git work "push" "-q" "origin" "la")
    (run! (partial keep! "agora") [".env" "conf/a.edn" "open.edn" ".DS_Store"])
    (testing "REQ-CHA-018: nothing is kept for a project, nothing is linked"
      (is (= 0 (:code (run monorepo #{} "open" "file" "auto_sim" "-i" "auto-sim#12"))))
      (is (= (str "!! " sut/emacs-file)
             (git (clone monorepo "file" "auto_sim") "status" "--porcelain" "--ignored"))))
    (testing "REQ-CHA-018: linked at the same path, at the opening and when a project is added"
      (doseq [[chantier args] {"file" ["add" "file" "agora"]
                               "autre" ["open" "autre" "agora" "-i" "agora#3"]}
              :let [{:keys [code printed]} (apply run monorepo #{} args)
                    at (partial clone monorepo chantier "agora")]]
        (is (= 0 code) printed)
        (doseq [path [".env" "conf/a.edn"]]
          (is (fs/sym-link? (at path)))
          (is (fs/relative? (fs/read-link (at path))))
          (is (= (str (fs/path root "secrets" "agora" path)) (str (fs/canonicalize (at path)))))
          (is (str/includes? printed (str path " linked"))))
        (is (= "" (git (at) "status" "--porcelain")) "git sees none of them")
        (testing "REQ-CHA-018: one git does not ignore is named, not linked; no content is shown"
          (is (not (fs/exists? (at "open.edn"))))
          (is (str/includes? printed "open.edn is not linked"))
          (is (not (str/includes? printed "hidden")))
          (is (not (str/includes? printed ".DS_Store"))))))
    (testing "REQ-CHA-018: a failure takes back the links, not what is kept"
      (is (= 1
             (:code (run monorepo #{"auto_sim"} "open" "raté" "agora" "auto_sim" "-i" "agora#3"))))
      (is (not (fs/exists? (clone monorepo "raté"))))
      (is (= "KEY=hidden" (slurp (str (fs/path root "secrets" "agora" ".env"))))))))

(deftest refusal-test
  (let [{:keys [root sim agora]
         :as monorepo}
        (monorepo)]
    (git (:bare agora) "branch" "taken" "la")
    (testing "REQ-CHA-013, REQ-CHA-015: refused before anything is created"
      (doseq [[args why] {["a/b" "auto_sim" "-i" "auto-sim#12"] "without `/`"
                          ["file" "-i" "auto-sim#12"] "Which projects?"
                          ["file" "nope" "-i" "auto-sim#12"] "Unknown: nope"
                          ["file" "auto_sim"] "For which issues?"
                          ["file" "auto_sim" "-i" "12"] "Not an issue: 12"
                          ["file" "auto_sim" "-i" "auto-sim#99"] "No such issue: auto-sim#99"
                          ["file" "auto_sim" "-i" "agora#4"] "Closed: https"
                          ["taken" "auto_sim" "agora" "-i" "agora#3"] "already on GitHub, in agora"}
              :let [{:keys [code printed linked started]} (apply run monorepo #{} "open" args)]]
        (is (= [1 {} []] [code linked started]) (str args))
        (is (str/includes? printed why))
        (is (not (fs/exists? (fs/path root clones/directory (first args)))))))
    (testing
      "REQ-CHA-013: a failure on the way takes back the clones and the branches already created"
      (let [{:keys [code printed linked started]}
            (run monorepo #{"agora"} "open" "file" "auto_sim" "agora" "-i" "agora#3")]
        (is (= [1 {"auto_sim" "I3"} []] [code linked started]))
        (is (str/includes? printed "GitHub did not create the branch file of agora"))
        (is (not (fs/exists? (clone monorepo "file"))))
        (is (= #{"main"} (branches (:bare sim))))
        (is (= #{"la" "taken"} (branches (:bare agora))))))
    (testing "REQ-CHA-013: when a project can't be added, the chantier is as before"
      (is (= 0 (:code (run monorepo #{} "open" "file" "auto_sim" "-i" "auto-sim#12"))))
      (let [read-all #(mapv (fn [f] (slurp (clone monorepo "file" f))) ["chantier.edn" "CLAUDE.md"])
            before (read-all)]
        (is (= 1 (:code (run monorepo #{"agora"} "add" "file" "auto-socle" "agora"))))
        (is (= before (read-all)))
        (is (= #{"clojure" "auto_sim" "bb.edn" "chantier.edn" "CLAUDE.md"}
               (set (map (comp str fs/file-name) (fs/list-dir (clone monorepo "file")))))))
      (is (= 1 (:code (run monorepo #{} "open" "file" "agora" "-i" "agora#3")))
          "a name is used once"))))
