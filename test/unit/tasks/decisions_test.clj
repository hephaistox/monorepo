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
   [tasks.decisions                 :as sut]
   [tasks.spec-decisions            :as spec-decisions]))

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
    (with-redefs [sut/with-socle (fn [_ f] (f (str root)))]
      (testing "REQ-DEC-002, REQ-DEC-005: each project is given its opinions, by its own command"
        (is (= 0 (sut/apply! printers (str root) (review ["p"]))))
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
        (is (pos? (sut/apply! printers (str root) (review ["p" "old" "none"]))))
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

(defn- spec
  "A sysreq of the requirements `{id statement}`, each under its opinion, if any."
  [requirements]
  (str "requirements \"R\" scoped-to R {\n"
       (str/join "\n"
                 (for [[id text opinion] requirements]
                   (str (when opinion (str "  // avis : accord 2027-01-01 " opinion "\n"))
                        "  "
                        id
                        " \"T\" : ubiquitous\n    \""
                        text
                        "\"\n    priority must\n")))
       "}\n"))

(defn- read-spec [requirements] (spec-decisions/read-file "specs/p.sysreq" (spec requirements)))

(deftest in-progress-test
  (let [one ["REQ-P-001" "Un."]
        two ["REQ-P-002" "Deux."]
        two' ["REQ-P-002" "Deux bis."]
        h #(:h (first (read-spec [%])))
        marked (fn [before now & messages]
                 (for [{:keys [nom titre champs choix en-cours]}
                       (sut/in-progress (read-spec before) (read-spec now) (str/join messages))
                       :when en-cours]
                   [nom choix titre (first (str/split (second (last champs)) #" "))]))]
    (testing "REQ-DEC-008: what is added or changed is to agree on, until it is on that very text"
      (is (= [["REQ-P-002" true "T" "Ajouté"]] (marked [one] [one two])))
      (is (= [["REQ-P-002" true "T" "Modifié"]] (marked [one two] [one two'])))
      (is (= 1 (count (marked [one] [one (conj two' (h two))]))) "agreed on another text")
      (is (empty? (marked [one] [one (conj two (h two))])))
      (is (empty? (marked [one two] [two one])) "moved"))
    (testing "REQ-DEC-008: what is removed is shown, until a commit agrees on it"
      (let [line #(str "M\n\nRetrait accepté : REQ-P-002 2027-01-01 " % "\n")]
        (is (= [["REQ-P-002" true "À retirer : T" "Retiré"]]
               (marked [one two] [one])
               (marked [one two] [one] (line "0123456789ab"))))
        (is (empty? (marked [one two] [one] (line (h two)))))))
    (testing "REQ-DEC-008: an agreement on the text removed is not one on its removal"
      (is (not= (h two) (:h (last (sut/in-progress (read-spec [one two]) (read-spec [one]) ""))))))
    (testing "REQ-DEC-008: a requirement setting a rule aside is shown too while it is in progress"
      (is (= [true]
             (map :choix
                  (sut/own-decisions {:registry (edn/read-string registry-text)
                                      :propres (sut/in-progress [] (read-spec [one]) "")})))))))

(deftest read-project-test
  (let [tmp (fs/create-temp-dir)
        remote (str (fs/path tmp "p.git"))
        dir (str (fs/path tmp "project"))
        git #(apply p/shell
                    {:dir dir
                     :out :string
                     :err :string}
                    "git" "-c"
                    "user.name=t" "-c"
                    "user.email=t@t" %&)
        write!
        (fn [f text] (fs/create-dirs (fs/parent (fs/path dir f))) (spit (str (fs/path dir f)) text))
        commit! (fn [] (git "add" "-A") (git "commit" "-q" "-m" "m"))
        facts #(let [{:keys [branch state behind propres]} (sut/read-project dir)]
                 [branch state behind (map :nom (filter :en-cours propres))])]
    (try (fs/create-dirs dir)
         (p/shell "git" "init" "-q" "--bare" remote)
         (git "init" "-q" "-b" "main")
         (git "remote" "add" "origin" remote)
         (testing "REQ-DEC-001: without a registry, it is no project of the socle"
           (is (nil? (sut/read-project dir))))
         (write! "specs/socle.edn" registry-text)
         (write! "specs/p.sysreq" (spec [["REQ-P-001" "Un."]]))
         (commit!)
         (git "push" "-q" "origin" "main")
         (testing "REQ-DEC-008: what is pushed has nothing to agree on, whatever the other files"
           (write! "code" "x")
           (is (= ["main" "pousse" 0 []] (facts))))
         (testing "REQ-DEC-008: read as it is in its directory, not committed, and left as it is"
           (write! "specs/p.sysreq" (spec [["REQ-P-001" "Un."] ["REQ-P-002" "Deux."]]))
           (write! "specs/p.domain" "domain")
           (let [before (:out (git "status" "--porcelain"))]
             (is (= ["main" "non" 0 ["REQ-P-002"]] (facts)))
             (is (= before (:out (git "status" "--porcelain")))))
           (is (contains? (:own (sut/read-project dir)) "REQ-P-002")))
         (testing "REQ-DEC-008: committed on a branch, then pushed"
           (git "switch" "-q" "-c" "work")
           (commit!)
           (is (= ["work" "commit" 0 ["REQ-P-002"]] (facts)))
           (git "push" "-q" "origin" "work:main")
           (is (= ["work" "pousse" 0 []] (facts))))
         (testing "REQ-DEC-008: an application is compared with la"
           (write! "specs/p.sysreq" (spec [["REQ-P-001" "Un."]]))
           (commit!)
           (git "push" "-q" "origin" "work:la")
           (is (= ["work" "pousse" 0 []] (facts))))
         (testing "REQ-DEC-008: one that lacks published commits is told"
           (git "reset" "-q" "--hard" "HEAD~1")
           (is (= 1 (nth (facts) 2))))
         (finally (fs/delete-tree tmp)))))

(deftest parse-args-test
  (testing "REQ-DEC-002: the two uses of the command"
    (is (= {} (sut/parse-args nil)))
    (is (= {:file "f"} (sut/parse-args ["f"])))
    (is (= {:apply "f"} (sut/parse-args ["--apply" "f"]))))
  (testing "REQ-DEC-008: a wrong use is told, not taken for a file; no branch is to be named"
    (doseq [args [["--apply"] ["--apply" "--x"] ["--branch" "b"] ["a" "b"]]]
      (is (:error (sut/parse-args args)) args))))
