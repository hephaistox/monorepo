(ns tasks.decisions-test
  "The decisions of the socle put together, and the opinions on them given to the projects."
  (:require
   [auto-build.tasks.socle-registry :as registry]
   [babashka.fs                     :as fs]
   [babashka.process                :as p]
   [cheshire.core                   :as json]
   [clojure.edn                     :as edn]
   [clojure.string                  :as str]
   [clojure.test                    :refer [deftest is testing]]
   [tasks.decisions                 :as sut]))

(def ^:private socle
  "// Inclut : aucun autre fichier
requirements \"R\" scoped-to R {
  REQ-A-001 \"Un\" : ubiquitous
    source \"Constraint: C\"
    :: \"Parce
        que\"
    \"Le projet doit
     faire.\"
    priority must

  REQ-A-002 \"Deux\" : ubiquitous
    \"Le projet doit.\"
    priority should
}
")

(def ^:private rules (registry/requirements socle))

(def ^:private registry-text
  ";; kept
{:adopte [\"socle_a.sysreq\"]
 :exigences {\"socle_a.sysreq\" {\"REQ-A-001\" {:titre \"Un\"
                                            :statut :derogation
                                            :raison \"r\"
                                            :par \"REQ-P-001\"
                                            :le \"2026-01-01\"
                                            :lu \"x\"}}}}
")

(def ^:private entry
  (get-in (edn/read-string registry-text) [:exigences "socle_a.sysreq" "REQ-A-001"]))

(def ^:private h (registry/digest (get-in rules ["REQ-A-001" :fingerprint]) entry))

(deftest decisions-test
  (testing "REQ-DEC-001: the text of the requirement, and each project it applies to with why"
    (let [dir (fs/create-temp-dir)]
      (try (spit (str (fs/path dir "socle_a.sysreq")) socle)
           (let [own (registry/requirements
                      "  REQ-P-001 \"P\" : ubiquitous\n    \"Il écarte.\"\n    priority must\n")
                 [one two] (sut/decisions dir
                                          [{:project "p"
                                            :registry (edn/read-string registry-text)
                                            :own own
                                            :issues {}}
                                           {:project "q"
                                            :registry {:adopte []}}])]
             (is (= ["Le projet doit faire." "Parce que" "must"]
                    ((juxt :enonce :pourquoi :priorite) one)))
             (is (= [["R" 0] ["R" 1]] (map (juxt :sujet :rang) [one two])))
             (is (= ["p"] (keys (:c one))) "q does not adopt the file")
             (is (= {:s "derogation"
                     :t "r"
                     :le "2026-01-01"
                     :par "REQ-P-001"
                     :parTexte "Il écarte."
                     :vieux true
                     :h h}
                    (get-in one [:c "p"])))
             (is (= "non-classee" (get-in two [:c "p" :s]))))
           (finally (fs/delete-tree dir))))))

(deftest digest-test
  (testing "REQ-DEC-003: an opinion no longer holds once the rule or the classification changed"
    (is (apply distinct?
               h
               (registry/digest "other" entry)
               (map #(registry/digest (get-in rules ["REQ-A-001" :fingerprint]) (merge entry %))
                    [{:statut :tenue} {:raison "s"} {:par "REQ-P-002"} {:issue 1}])))
    (is (= h
           (registry/digest (get-in rules ["REQ-A-001" :fingerprint])
                            (assoc entry :le "2027-01-01"))))))

(deftest entry-opinions-test
  (testing "REQ-DEC-002: an agreement is on every project, a refusal on the ones it names"
    (let [data {:le "d"
                :lu {:p "1"
                     :q "2"}}
          opinions #(sut/entry-opinions [{:id "REQ-A-001"
                                          :data (merge data %)}])]
      (is (= [["p"
               "REQ-A-001"
               {:verdict :accord
                :le "d"
                :lu "1"}]
              ["q"
               "REQ-A-001"
               {:verdict :accord
                :le "d"
                :lu "2"}]]
             (opinions {:v "accord"
                        :c " "})))
      (is (= [["q"
               "REQ-A-001"
               {:verdict :refus
                :le "d"
                :lu "2"
                :commentaire "non"}]]
             (opinions {:v "refus"
                        :c "non"
                        :non ["q"]})))
      (is (= 2 (count (opinions {:v "refus"}))))
      (is (empty? (opinions {:v ""}))))))

(deftest spec-opinions-test
  (testing "REQ-DEC-005: the opinions on the specs are by file, apart from the ones on the socle"
    (let [reviews [{:id "x"
                    :data {:v "accord"
                           :c ""
                           :le "d"
                           :lu {:p "1"}
                           :d {:p "p"
                               :f "specs/p.prd"
                               :id "x"}}}
                   {:id "REQ-A-001"
                    :data {:v "accord"
                           :le "d"
                           :lu {:p "2"}}}]]
      (is (= {["p" "specs/p.prd"] [["x"
                                    {:verdict :accord
                                     :le "d"
                                     :lu "1"
                                     :commentaire ""}]]}
             (sut/spec-opinions reviews)))
      (is (= ["REQ-A-001"] (map second (sut/entry-opinions reviews)))))))

(deftest apply-test
  (let [root (fs/create-temp-dir)
        said (atom [])
        say (fn [& texts] (swap! said conj (str/join " " texts)))
        printers {:title say
                  :normalln say
                  :errorln say
                  :uri-str str}
        project!
        (fn [n task]
          (fs/create-dirs (fs/path root n))
          (p/shell {:dir (str (fs/path root n))} "git init -q")
          (p/shell {:dir (str (fs/path root n))} "git remote add origin" (str "git@h:o/" n ".git"))
          (spit (str (fs/path root n "bb.edn")) (pr-str {:tasks {'socle task}})))
        review (fn [projects]
                 (let [f (str (fs/path root "reviews.json"))]
                   (spit f
                         (json/generate-string [{:id "REQ-A-001"
                                                 :data {:v "accord"
                                                        :le "2026-12-26"
                                                        :lu (zipmap projects (repeat "h"))}}
                                                {:id "x"
                                                 :data {:v "refus"
                                                        :c "non"
                                                        :le "2026-12-26"
                                                        :lu {"p" "h2"}
                                                        :d {:p "p"
                                                            :f "specs/p.prd"
                                                            :id "x"}}}]))
                   f))
        given (str (fs/path root "given.edn"))]
    (project! "p"
              (list 'spit
                    given
                    '(pr-str [(first *command-line-args*) (slurp (second *command-line-args*))])))
    (project! "old" '(do (println "Unknown option: \"--opinions\"") (System/exit 2)))
    (with-redefs [sut/with-socle (fn [_ _ f] (f (str root)))]
      (testing "REQ-DEC-002, REQ-DEC-005: each project is given its opinions, by its own command"
        (is (= 0 (sut/apply! printers (str root) (review ["p"]) nil)))
        (let [[option text] (edn/read-string (slurp given))]
          (is (= "--opinions" option))
          (is (= {:rules [["REQ-A-001"
                           {:verdict :accord
                            :le "2026-12-26"
                            :lu "h"}]]
                  :specs {"specs/p.prd" [["x"
                                          {:verdict :refus
                                           :le "2026-12-26"
                                           :lu "h2"
                                           :commentaire "non"}]]}
                  :socle (str (fs/canonicalize root))}
                 (edn/read-string text)))))
      (testing "REQ-DEC-003: one that writes nothing, or is not here, is named and fails"
        (is (pos? (sut/apply! printers (str root) (review ["p" "old" "none"]) nil)))
        (is (some #(str/starts-with? % "old - nothing written") @said))
        (is (some #{"none is not here"} @said))))
    (fs/delete-tree root)))

(deftest own-decisions-test
  (testing "REQ-DEC-006: a requirement setting a rule of the socle aside is judged with that rule"
    (is (= [false true]
           (map :choix
                (sut/own-decisions {:registry (edn/read-string registry-text)
                                    :propres [{:nom "REQ-P-001"
                                               :choix true}
                                              {:nom "REQ-P-002"
                                               :choix true}]}))))))

(deftest subjects-test
  (testing "REQ-DEC-001: each requirement is under the context it is written in"
    (is
     (=
      {"REQ-A-001" {:sujet "Un"
                    :rang 0}
       "REQ-B-001" {:sujet "Deux"
                    :rang 1}}
      (sut/subjects
       "requirements \"Un\" scoped-to U {\n  REQ-A-001 \"a\" : x\n}\nrequirements \"Deux\" scoped-to D {\n  REQ-B-001 \"b\" : x\n}\n")))))

(deftest read-ref-test
  (let [tmp (fs/create-temp-dir)
        remote (str (fs/path tmp "remote.git"))
        dir (str (fs/path tmp "project"))
        git #(apply p/shell
                    {:dir dir
                     :out :string
                     :err :string}
                    "git" "-c"
                    "user.name=t" "-c"
                    "user.email=t@t" %&)
        commit! #(git "commit" "-q" "--allow-empty" "-m" %)]
    (try (fs/create-dirs dir)
         (p/shell "git" "init" "-q" "--bare" remote)
         (git "init" "-q" "-b" "main")
         (git "remote" "add" "origin" remote)
         (commit! "one")
         (git "push" "-q" "origin" "main")
         (testing
           "REQ-DEC-007: without the branch, or without asking for one, what is published is read"
           (is (= "origin/main" (sut/read-ref dir nil)))
           (is (= "origin/main" (sut/read-ref dir "work"))))
         (testing "REQ-DEC-007: a tag of that name is not the branch"
           (git "tag" "work")
           (is (= "origin/main" (sut/read-ref dir "work")))
           (git "tag" "-d" "work"))
         (testing "REQ-DEC-007: the local branch is read while it holds work not published"
           (git "switch" "-q" "-c" "work")
           (is (= "origin/main" (sut/read-ref dir "work")) "nothing on it yet")
           (commit! "two")
           (is (= "refs/heads/work" (sut/read-ref dir "work")))
           (is (= "origin/main" (sut/read-ref dir nil))))
         (testing "REQ-DEC-007: once delivered, then deleted, what is published is read"
           (git "push" "-q" "origin" "work:main")
           (is (= "origin/main" (sut/read-ref dir "work")))
           (git "switch" "-q" "main")
           (git "branch" "-q" "-D" "work")
           (is (= "origin/main" (sut/read-ref dir "work"))))
         (testing "REQ-DEC-007: an application falls back on la, when it has all of main"
           (git "push" "-q" "origin" "origin/main:refs/heads/la")
           (git "fetch" "-q" "origin")
           (is (= "origin/la" (sut/read-ref dir "work"))))
         (finally (fs/delete-tree tmp)))))

(deftest branch-of-test
  (let [root (fs/create-temp-dir)
        dir #(str (fs/path root %))
        repo! (fn [d branch]
                (fs/create-dirs (dir d))
                (p/shell {:dir (dir d)} "git" "init" "-q" "-b" branch))
        branches #(map (sut/branch-of (str root) %) (map dir ["a" "b" "socle" "other"]))]
    (try (repo! "a" "work")
         (repo! "b" "main")
         (repo! "socle" "rules")
         (repo! "other" "work")
         (testing "REQ-DEC-001: out of a chantier, no local branch is read"
           (is (= [nil nil nil nil] (branches nil))))
         (spit (dir "chantier.edn")
               (pr-str {:projects {'x/a "a"
                                   'x/b "b"}
                        :socle "socle"}))
         (testing
           "REQ-DEC-008: each project of the chantier, and its socle, on its own branch, no other"
           (is (= ["work" "main" "rules" nil] (branches nil))))
         (testing "REQ-DEC-008: the branch given wins" (is (= ["b" "b" "b" "b"] (branches "b"))))
         (testing "REQ-DEC-008: without a branch checked out, what is published is read"
           (p/shell {:dir (dir "a")}
                    "git" "-c"
                    "user.name=t" "-c"
                    "user.email=t@t" "commit"
                    "-q" "--allow-empty"
                    "-m" "one")
           (p/shell {:dir (dir "a")} "git" "checkout" "-q" "--detach")
           (is (nil? (first (branches nil)))))
         (finally (fs/delete-tree root)))))

(deftest parse-args-test
  (testing "REQ-DEC-007: the branch goes with both uses of the command"
    (is (= {} (sut/parse-args nil)))
    (is (= {:branch "b"
            :file "f"}
           (sut/parse-args ["--branch" "b" "f"])
           (sut/parse-args ["f" "--branch" "b"])))
    (is (= {:apply "f"
            :branch "b"}
           (sut/parse-args ["--apply" "f" "--branch" "b"]))))
  (testing "A wrong use is told, not taken for a file"
    (doseq [args [["--branch"] ["--apply"] ["--branch" "--apply" "f"] ["--brnch" "b"] ["a" "b"]]]
      (is (:error (sut/parse-args args)) args))))
