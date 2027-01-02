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
   [tasks.clones                    :as clones]
   [tasks.decisions                 :as sut]
   [tasks.spec-decisions            :as spec-decisions])
  (:import (java.time Duration Instant)))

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
        (is
         (= 0
            (sut/apply! printers (str root) {:dirs {"p" (str (fs/path root "p"))}} (review ["p"]))))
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
      (testing
        "REQ-DEC-003: one that writes nothing is named and fails; one that is not here is told"
        (is (pos? (sut/apply! printers
                              (str root)
                              {:dirs (into {} (for [n ["p" "old"]] [n (str (fs/path root n))]))}
                              (review ["p" "old" "none"]))))
        (is (some #(str/starts-with? % "old - nothing written") @said))
        (is (some #(str/ends-with? % "not written: none") @said))))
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
                       (sut/changes (read-spec before) (read-spec now) (str/join messages))
                       :when en-cours]
                   [nom choix titre (first (str/split (second (last champs)) #" "))]))]
    (testing "REQ-DEC-009: what is added or changed is to agree on, until it is on that very text"
      (is (= [["REQ-P-002" true "T" "Ajouté"]] (marked [one] [one two])))
      (is (= [["REQ-P-002" true "T" "Modifié"]] (marked [one two] [one two'])))
      (is (= 1 (count (marked [one] [one (conj two' (h two))]))) "agreed on another text")
      (is (empty? (marked [one] [one (conj two (h two))])))
      (is (empty? (marked [one two] [two one])) "moved"))
    (testing "REQ-DEC-009: what is removed is shown, until a commit agrees on it"
      (let [line #(str "M\n\nRetrait accepté : REQ-P-002 2027-01-01 " % "\n")]
        (is (= [["REQ-P-002" true "À retirer : T" "Retiré"]]
               (marked [one two] [one])
               (marked [one two] [one] (line "0123456789ab"))))
        (is (empty? (marked [one two] [one] (line (h two)))))))
    (testing "REQ-DEC-009: an agreement on the text removed is not one on its removal"
      (is (not= (h two) (:h (last (sut/changes (read-spec [one two]) (read-spec [one]) ""))))))
    (testing "REQ-DEC-009: only what changes is given, agreed or not, with its former text"
      (let [changes #(sut/changes (read-spec %1) (read-spec %2) "")
            [modified :as all] (changes [one two] [one (conj two' (h two'))])]
        (is (= 1 (count all)))
        (is (= ["Deux bis." "Deux." true nil]
               ((juxt :enonce (comp :enonce :avant) :choix :en-cours) modified)))
        (is (nil? (:avant (first (changes [one] [one two])))))
        (is (empty? (changes [one two] [(conj one (h one)) two])) "an opinion is no change")))))

(defn- git
  [dir & args]
  (:out (apply p/shell
               {:dir (str dir)
                :out :string
                :err :string}
               "git" "-c"
               "user.name=t" "-c"
               "user.email=t@t" args)))

(defn- write!
  [text & path]
  (let [f (apply fs/path path)]
    (fs/create-dirs (fs/parent f))
    (spit (str f) text)))

(defn- commit! [dir message] (git dir "add" "-A") (git dir "commit" "-q" "-m" message))

(deftest read-clone-test
  (let [tmp (fs/create-temp-dir)
        remote (str (fs/path tmp "p.git"))
        dir (str (fs/path tmp "project"))
        facts #(let [{:keys [branch state behind propres changed]} (sut/read-clone dir
                                                                                   "origin/main")]
                 [branch state behind (map :nom propres) changed])]
    (try
      (fs/create-dirs dir)
      (git tmp "init" "-q" "--bare" remote)
      (git dir "init" "-q" "-b" "main")
      (git dir "remote" "add" "origin" remote)
      (testing "REQ-DEC-001: without a registry, it is no project of the socle"
        (is (nil? (sut/read-clone dir "origin/main"))))
      (write! registry-text dir "specs/socle.edn")
      (write! (spec [["REQ-P-001" "Un."]]) dir "specs/p.sysreq")
      (commit! dir "m")
      (git dir "push" "-q" "origin" "main")
      (testing "REQ-DEC-009: what is pushed changes nothing, whatever the other files"
        (write! "x" dir "code")
        (is (= ["main" "pousse" 0 [] #{}] (facts))))
      (testing "REQ-DEC-009: read as it is in its directory, not committed, and left as it is"
        (write! (spec [["REQ-P-001" "Un."] ["REQ-P-002" "Deux."]]) dir "specs/p.sysreq")
        (write! (str/replace registry-text ":raison \"r\"" ":raison \"s\"") dir "specs/socle.edn")
        (let [before (git dir "status" "--porcelain")]
          (is (= ["main" "non" 0 ["REQ-P-002"] #{"REQ-A-001"}] (facts)))
          (is (= before (git dir "status" "--porcelain"))))
        (is (contains? (:own (sut/read-clone dir "origin/main")) "REQ-P-002")))
      (testing "REQ-DEC-009: committed on a branch, then on its branch of arrival"
        (git dir "switch" "-q" "-c" "work")
        (commit! dir "m")
        (is (= ["work" "commit" 0 ["REQ-P-002"] #{"REQ-A-001"}] (facts)))
        (git dir "push" "-q" "origin" "work:main")
        (is (= ["work" "pousse" 0 [] #{}] (facts))))
      (testing "REQ-DEC-009: one that lacks published commits is told"
        (git dir "reset" "-q" "--hard" "HEAD~1")
        (is (= 1 (nth (facts) 2))))
      (testing "REQ-DEC-008: what is published is read without any file checked out"
        (git tmp "clone" "-q" "-b" "main" "--no-checkout" remote "published")
        (let [{:keys [propres own state]} (sut/read-published (str (fs/path tmp "published")))]
          (is (= ["REQ-P-001" "REQ-P-002"] (map :nom propres) (keys (into (sorted-map) own))))
          (is (= "pousse" state))))
      (testing "REQ-DEC-005: an opinion or a date is no change of a registry"
        (let [registry #(edn/read-string (str/replace registry-text ":le \"2026-01-01\"" %))]
          (is (empty? (sut/changed-entries (registry ":le \"2026-01-01\"")
                                           (registry
                                            ":le \"2027-01-01\" :avis {:verdict :accord}"))))))
      (finally (fs/delete-tree tmp {:force true})))))

(deftest chantiers-test
  (let [root (str (fs/canonicalize (fs/create-temp-dir)))
        hub (fn [repo] (str (fs/path root "hub" (str repo ".git"))))
        dir (fn [chantier & path] (str (apply fs/path root "chantiers" chantier path)))
        said (atom [])
        say (fn [& texts] (swap! said conj (str/join " " texts)) nil)
        run (fn [chantier & args]
              (reset! said [])
              (sut/run (assoc (zipmap [:title :normalln :errorln] (repeat say)) :uri-str str)
                       root
                       args
                       (if chantier
                         {:chantier chantier
                          :dir (dir chantier)
                          :dirs (into {}
                                      (for [d (fs/list-dir (dir chantier))
                                            :when (fs/directory? (fs/path d ".git"))]
                                        [(str (fs/file-name d)) (str d)]))}
                         {})))
        written (fn [base f]
                  (json/parse-string (slurp (str (fs/path base "target" "decisions" f))) true))
        work (fn [chantier repo target & files]
               (git root "clone" "-q" "-b" target (hub repo) (dir chantier repo))
               (git (dir chantier repo) "switch" "-q" "-c" chantier)
               (doseq [[f text] (partition 2 files)] (write! text (dir chantier repo) f)))
        requirement (fn [id text] (spec [[id text]]))]
    (write! (pr-str {:projects ["app"]
                     :target-branches {"app" "la"}})
            root
            "projects.edn")
    (doseq [[repo target files] [["app"
                                  "la"
                                  {"specs/socle.edn" registry-text
                                   "specs/p.sysreq" (requirement "REQ-P-001" "Un.")}]
                                 ["monorepo" "main" {"specs/socle.edn" registry-text}]
                                 ["auto-socle"
                                  "main"
                                  {"specs/socle.edn" "{:adopte []}"
                                   "socle_a.sysreq" socle}]]
            :let [seed (str (fs/path root "seed" repo))]]
      (fs/create-dirs seed)
      (fs/create-dirs (fs/path root "hub"))
      (git root "init" "-q" "--bare" "-b" target (hub repo))
      (git seed "init" "-q" "-b" target)
      (doseq [[f text] files] (write! text seed f))
      (commit! seed "m")
      (git seed "push" "-q" (hub repo) target))
    (doseq [c ["file" "autre"]] (write! "{}" (dir c) "chantier.edn"))
    (work "file"
          "app" "la"
          "specs/p.sysreq" (requirement "REQ-P-001" "Un de file.")
          "specs/socle.edn" (str/replace registry-text ":raison \"r\"" ":raison \"s\""))
    (work "file"
          "auto-socle" "main"
          "socle_a.sysreq" (str/replace socle "  REQ-A-002" "  REQ-A-003"))
    (work "autre" "app" "la" "specs/p.sysreq" (requirement "REQ-P-001" "Un d'autre."))
    (with-redefs [clones/address hub]
      (testing
        "REQ-DEC-008: without a chantier, all that is published, the monorepo included, and nothing of the chantiers"
        (is (= 0 (run nil)) (str @said))
        (is (= ["app" "auto-socle" "monorepo"]
               (sort (map :project (:projets (written root "decisions.json"))))))
        (is (= ["r" "r"] (map :t (vals (:c (first (:regles (written root "decisions.json"))))))))
        (is (= ["Un."] (map :enonce (:app (written root "propres.json"))))))
      (testing
        "REQ-DEC-015: every chantier open is written beside it, one that changes no spec too, and their list"
        (write! "{}" (dir "vide") "chantier.edn")
        (write! "[]" root "target" "decisions" "chantier-ferme-propres.json")
        (is (= 0 (run nil)) (str @said))
        (is (= ["autre" "file" "vide"] (sort (written root "chantiers.json"))))
        (is (= "file" (:chantier (written root "chantier-file-decisions.json"))))
        (is (= [["Un de file."] ["Un d'autre."] []]
               (for [c ["file" "autre" "vide"]]
                 (map :enonce (:app (written root (str "chantier-" c "-propres.json")))))))
        (is (not (fs/exists? (fs/path root "target" "decisions" "chantier-ferme-propres.json")))
            "one closed since is no longer there")
        (fs/delete-tree (dir "vide")))
      (testing "REQ-DEC-016: with the day and the time they are read"
        (is (every? #(< -60
                        (.toSeconds (Duration/between (Instant/parse (:genere (written root %)))
                                                      (Instant/now)))
                        60)
                    ["decisions.json" "chantier-file-decisions.json"])))
      (testing
        "REQ-DEC-009: in a chantier, only what it changes, the rules of the socle and their removals included"
        (is (= 0 (run "file")) (str @said))
        (let [{:keys [chantier regles projets]} (written (dir "file") "decisions.json")
              {:keys [app auto-socle]} (written (dir "file") "propres.json")]
          (is (= "file" chantier))
          (is (= #{["app" "non"] ["auto-socle" "non"]}
                 (set (map (juxt :project (comp :s first :etats)) projets))))
          (is (= [["REQ-A-001" "s" "r"]]
                 (map (juxt :id (comp :t :app :c) (comp :t :avant :app :c)) regles)))
          (is (= [["Un de file." "Un."]] (map (juxt :enonce (comp :enonce :avant)) app)))
          (is (= ["REQ-A-003" "REQ-A-002"] (map :nom auto-socle)))
          (is (str/starts-with? (:titre (second auto-socle)) "À retirer"))))
      (testing "REQ-DEC-010: what another chantier changes too is told, in both"
        (is (= [["autre"]] (map :aussi (:app (written (dir "file") "propres.json")))))
        (is (some #(str/includes? % "Changed too in autre: REQ-P-001") @said))
        (is (= 0 (run "autre")))
        (is (= [["file"]] (map :aussi (:app (written (dir "autre") "propres.json"))))))
      (testing "REQ-DEC-002: the opinions are written in the clones of the chantier only"
        (let [id (fn [c p n] (nth (p (written (dir c) "propres.json")) n))
              review (fn [v p {:keys [id h f]}]
                       {:id id
                        :data {:v v
                               :le "2027-01-02"
                               :lu {p h}
                               :d {:p p
                                   :f f
                                   :id id}}})
              given (str (fs/path root "given.edn"))
              task {:tasks {'socle (list 'spit given '(slurp (second *command-line-args*)))}}
              apply! (fn [& reviews]
                       (fs/delete-if-exists given)
                       (write! (json/generate-string reviews) (dir "file") "avis.json")
                       [(run "file" "--apply" "avis.json")
                        (when (fs/exists? given) (edn/read-string (slurp given)))])]
          (write! (pr-str task) (dir "file" "app") "bb.edn")
          (let [mine (id "file" :app 0)
                [code opinions] (apply! (review "accord" "app" mine))]
            (is (= 0 code))
            (is (= {"specs/p.sysreq" [[(:id mine)
                                       {:verdict :accord
                                        :le "2027-01-02"
                                        :lu (:h mine)
                                        :commentaire nil}]]}
                   (:specs opinions))))
          (is (= [0 nil]
                 (apply! (review "accord" "app" (id "autre" :app 0))
                         (review "accord" "absent" (id "file" :app 0)))))
          (is (some #(str/includes? % "left to it: autre") @said))
          (is (some #(str/includes? % "not written: absent") @said))
          (testing "REQ-DEC-009: a removal agreed is for the message of a commit"
            (let [removed (id "file" :auto-socle 1)]
              (is (= [0 nil] (apply! (review "accord" "auto-socle" removed))))
              (is (some #(re-matches #"Retrait accepté : REQ-A-002 2027-01-02 [0-9a-f]{12}" %)
                        @said))))))
      (testing "REQ-DEC-002: outside a chantier, there is no clone to write in"
        (is (= 1 (run nil "--apply" "f")))))
    (fs/delete-tree root {:force true})))

(deftest correction-test
  (let [root (fs/create-temp-dir)
        dir (str (fs/path root "p"))
        said (atom [])
        say (fn [& texts] (swap! said conj (str/join " " texts)) nil)
        file "specs/p.sysreq"
        text (spec [["REQ-P-001" "Un."] ["REQ-P-002" "Deux\n     lignes."]])
        [one two] (spec-decisions/read-file file text)
        now #(slurp (str (fs/path dir file)))
        ;; does what `bb socle --opinions` of auto-build does of a decision of the project
        socle-task
        '(let
          [{[[file [[id {:keys [verdict le lu]}]]]] :specs}
           (update (clojure.edn/read-string (slurp (second *command-line-args*))) :specs seq)
           text
           (slurp file)]
          (when (babashka.fs/exists? "refuses") (System/exit 1))
          (spit
           file
           (clojure.string/replace
            text
            (re-pattern "(?m)^  (REQ-P-002)")
            (str "  // avis : " (name verdict) " " le " " lu "\n  $1"))))
        apply-with! (fn [data]
                      (let [f (str (fs/path root "reviews.json"))]
                        (reset! said [])
                        (spit f
                              (json/generate-string [{:id (:id two)
                                                      :data (merge {:v "accord"
                                                                    :c ""
                                                                    :le "2027-01-01"
                                                                    :lu {"p" (:h two)}
                                                                    :corrige [{:avant "Deux lignes."
                                                                               :apres "Deux\nbis."}]
                                                                    :d {:p "p"
                                                                        :f file
                                                                        :id (:id two)}}
                                                                   data)}]))
                        (sut/apply! {:title say
                                     :normalln say
                                     :errorln say
                                     :uri-str str}
                                    (str root)
                                    {:dirs {"p" dir}}
                                    f)))
        said? (fn [s] (some #(str/includes? % s) @said))
        left-alone? (fn [code why] (and (= 1 code) (= text (now)) (said? why)))]
    (write! text dir file)
    (git dir "init" "-q")
    (git dir "remote" "add" "origin" "git@h:o/p.git")
    (write! (pr-str {:tasks {'socle socle-task}}) dir "bb.edn")
    (with-redefs [sut/with-socle (fn [_ _ f] (f (str root)))
                  sut/specy-refusal (fn [_ _ text]
                                      (when (str/includes? text "illisible") "line 3"))]
      (testing
        "REQ-DEC-014: a text changed since, or that specy refuses, is left as it is, and fails"
        (is (left-alone? (apply-with! {:lu {"p" "0123456789ab"}}) "changed since it was read"))
        (is (left-alone? (apply-with! {:corrige [{:avant "Deux lignes."
                                                  :apres "illisible"}]})
                         "specy refuses it: line 3"))
        (is (left-alone? (apply-with! {:corrige [{:avant "Trois."
                                                  :apres "Quatre."}]})
                         "not there"))
        (is (left-alone? (apply-with! {:corrige [{:avant "Deux lignes."
                                                  :apres "dit \"oui\""}]})
                         "use « »"))
        (is (left-alone? (apply-with! {:d {:p "p"
                                           :f "../p.sysreq"
                                           :id (:id two)}})
                         "no spec of the project")))
      (testing "REQ-DEC-014: without its agreement written, the text is not corrected"
        (write! "" dir "refuses")
        (is (left-alone? (apply-with! {}) "left as it was"))
        (fs/delete (fs/path dir "refuses")))
      (testing "REQ-DEC-013: a rule of the socle is corrected in the socle only"
        (is (left-alone? (apply-with! {:d nil}) "in the specs of the socle")))
      (testing
        "REQ-DEC-013: the text is written in the place of the former one, agreed on, not committed"
        (is (= 0 (apply-with! {})))
        (let [[one' two' :as all] (spec-decisions/read-file file (now))]
          (is (= 2 (count all)))
          (is (= (:h one) (:h one')) "the others are left alone")
          (is (= "Deux bis." (:enonce two')))
          (is (= ["accord" (:h two')] ((juxt :verdict :lu) (:avis two'))))
          (is (str/includes? (git dir "status" "--porcelain") "??"))))
      (testing "REQ-DEC-013: given again, it is already there"
        (let [before (now)]
          (is (= 0 (apply-with! {})))
          (is (said? "already corrected"))
          (is (= before (now))))))
    (fs/delete-tree root)))

(deftest corrected-text-test
  (let [correct (fn [file text & corrections]
                  (let [{:keys [id h]} (first (spec-decisions/read-file file text))]
                    (spec-decisions/correct file
                                            text
                                            id
                                            h
                                            (for [[a b] corrections]
                                              {:avant a
                                               :apres b}))))]
    (testing "REQ-DEC-013: the statement and the reason, on lines cut as the others"
      (let
        [long-text (str/join " " (repeat 30 "mot long"))
         text
         "  REQ-P-001 \"T\" : ubiquitous\n    :: \"Ancienne\n        raison\"\n    \"Un.\"\n    priority must\n"
         after (:text (correct "p.sysreq" text ["Ancienne raison" long-text] ["Un." "Une."]))
         [{:keys [enonce champs]}] (spec-decisions/read-file "p.sysreq" after)]
        (is (= ["Une." [["Pourquoi" long-text]]] [enonce champs]))
        (is (every? #(>= 120 (count %)) (str/split-lines after)))
        (is (re-find #"\n        \S" after) "below the first word")))
    (testing "REQ-DEC-013: an acceptance criterion"
      (is (str/includes?
           (:text (correct
                   "p.prd"
                   "  feature FEAT-001 \"F\" {\n    summary \"S\"\n    AC-001-01 \"Avant\"\n  }\n"
                   ["Avant" "Après $1"]))
           "AC-001-01 \"Après $1\"")))))

(deftest parse-args-test
  (testing "REQ-DEC-002: the two uses of the command"
    (is (= {} (sut/parse-args nil)))
    (is (= {:file "f"} (sut/parse-args ["f"])))
    (is (= {:apply "f"} (sut/parse-args ["--apply" "f"]))))
  (testing "REQ-DEC-008: a wrong use is told, not taken for a file; no branch is to be named"
    (doseq [args [["--apply"] ["--apply" "--x"] ["--branch" "b"] ["a" "b"]]]
      (is (:error (sut/parse-args args)) args))))

(deftest every-opinion-test
  (testing
    "The published text and the one of a chantier were both judged: each opinion is given, the last one last"
    (let [rule {:id "REQ-A-001"
                :data {:v "accord"
                       :le "2027-01-02"
                       :lu {:agora "new"}
                       :deja [{:v "refus"
                               :c "non"
                               :le "2027-01-01"
                               :lu {:agora "old"}}]}}
          own {:id "x"
               :data {:v "accord"
                      :le "2027-01-02"
                      :lu {:agora "n"}
                      :d {:p "agora"
                          :f "specs/agora.sysreq"
                          :id "x"}
                      :deja [{:v "accord"
                              :le "2027-01-01"
                              :lu {:agora "o"}}]}}
          {:strs [agora]} (sut/to-write [rule own])]
      (is (= [["REQ-A-001" :refus "old"] ["REQ-A-001" :accord "new"]]
             (map (fn [[id {:keys [verdict lu]}]] [id verdict lu]) (:rules agora))))
      (is (= ["o" "n"] (map (comp :lu second) (get-in agora [:specs "specs/agora.sysreq"])))))))
