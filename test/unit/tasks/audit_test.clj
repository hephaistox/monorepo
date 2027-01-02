(ns tasks.audit-test
  "What the audit agent doesn't judge, `tools/audit/audit.py`: the rules to read again, and what its verdicts change."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [cheshire.core    :as json]
   [clojure.string   :as str]
   [clojure.test     :refer [deftest is testing]]))

(defn- entry [[id fields]] (str "   \"" id "\"\n   {" fields "}\n"))

(defn- registry
  [entries]
  (str "{:exigences\n {\"socle_depot.sysreq\"\n  {\n" (str/join (map entry entries)) "}}}\n"))

(defn- git
  [dir & args]
  (str/trim (:out (apply p/shell
                         {:dir (str dir)
                          :out :string
                          :err :string}
                         "git" "-c"
                         "user.name=t" "-c"
                         "user.email=t@example.org" args))))

(defn- commit!
  [dir files]
  (doseq [[file content] files]
    (fs/create-dirs (fs/parent (fs/path dir file)))
    (spit (str (fs/path dir file)) content))
  (git dir "add" ".")
  (git dir "commit" "-q" "-m" "x")
  (git dir "rev-parse" "HEAD"))

(defn- audit
  [work repos & args]
  (apply p/shell
         {:out :string
          :err :string
          :continue true
          :extra-env {"AUDIT_TRAVAIL" (str work)
                      "AUDIT_DEPOTS" (str repos)}}
         "python3"
         "tools/audit/audit.py"
         args))

(deftest audit-test
  (let [tmp (fs/create-temp-dir)
        origins (fs/path tmp "origins")
        repos (fs/path tmp "repos")
        work (fs/path tmp "work")
        read-json #(json/parse-string (slurp (str (fs/path work %))))
        lib (fs/path origins "lib")
        socle (fs/path origins "auto-socle")]
    (doseq [d [lib socle repos (fs/path work "page")]] (fs/create-dirs d))
    (doseq [d [lib socle]] (git d "init" "-q" "-b" "main"))
    (commit! socle {"socle_depot.sysreq" "  REQ-AAA-001 \"Une\" : x\n    \"Le texte.\"\n"})
    (let [before (commit! lib
                          {"src/a.clj" "1"
                           "src/b.clj" "1"
                           "specs/socle.edn"
                           (registry {"REQ-AAA-001" ":statut :tenue :preuve \"src/a.clj\""
                                      "REQ-AAA-002" ":statut :tenue :preuve \"src/b.clj\""
                                      "REQ-AAA-003" ":statut :tenue :preuve \"README\""
                                      "REQ-AAA-004" ":statut :tenue :preuve \"README\""
                                      "REQ-AAA-005" ":statut :ecart :detail \"src/a.clj\""})})]
      (doseq [[n d] {"lib" lib
                     "auto-socle" socle}]
        (git repos "clone" "-q" (str d) n))
      (let [after (commit! lib
                           {"src/a.clj" "2"
                            "specs/socle.edn"
                            (registry {"REQ-AAA-001" ":statut :tenue :preuve \"src/a.clj\""
                                       "REQ-AAA-002"
                                       ":raison \"Redite\" :statut :tenue :preuve \"src/b.clj\""
                                       "REQ-AAA-003" ":statut :tenue :preuve \"LICENSE\""
                                       "REQ-AAA-004" ":statut :tenue :preuve \"README\""
                                       "REQ-AAA-005" ":statut :ecart :detail \"src/a.clj\""})})]
        (spit (str (fs/path work "page/audit-lib.json"))
              (json/generate-string {:le "2026-01-01"
                                     :lu before
                                     :issue "https://example.org/1"
                                     :constats {"REQ-AAA-002" {:v "ok"
                                                               :c ""
                                                               :s "tenue"
                                                               :t "src/b.clj"}
                                                "REQ-AAA-004" {:v "faux"
                                                               :c "Non."
                                                               :s "tenue"
                                                               :t "README"}}}))
        (testing
          "REQ-DEC-018 a proof naming a changed file, a changed classification, an open finding; neither a gap nor a reason restated"
          (let [{:keys [exit err]} (audit work repos "choisir" "lib" "main")] (is (zero? exit) err))
          (is
           (= {"REQ-AAA-001" "preuve modifiée : src/a.clj"
               "REQ-AAA-003" "classement modifié"
               "REQ-AAA-004" "constat encore ouvert"}
              (into {} (map (juxt #(get % "id") #(get % "pourquoi"))) (read-json "travail.json"))))
          (is (str/includes? (get (first (read-json "travail.json")) "regle") "Le texte.")))
        (testing "REQ-DEC-019 a rule left without a verdict is refused"
          (spit (str (fs/path work "verdicts.json")) "[{\"id\":\"REQ-AAA-001\",\"v\":\"ok\"}]")
          (is (not (zero? (:exit (audit work repos "ecrire" "lib"))))))
        (testing "REQ-DEC-019 a finding is added or removed, in the file of the project"
          (spit (str (fs/path work "verdicts.json"))
                (json/generate-string [{:id "REQ-AAA-001"
                                        :v "faux"
                                        :c "a.clj:1"}
                                       {:id "REQ-AAA-003"
                                        :v "ok"}
                                       {:id "REQ-AAA-004"
                                        :v "ok"}]))
          (let [{:keys [exit err out]} (audit work repos "ecrire" "lib")]
            (is (zero? exit) err)
            (is (str/includes? out "à ajouter à l'issue : ['REQ-AAA-001']"))
            (is (str/includes? out "à cocher dans l'issue : ['REQ-AAA-004']")))
          (let [{:strs [lu issue constats]} (read-json "sortie/audit-lib.json")]
            (is (= [after "https://example.org/1"] [lu issue]))
            (is (= {"REQ-AAA-001" "faux"
                    "REQ-AAA-002" "ok"
                    "REQ-AAA-003" "ok"
                    "REQ-AAA-004" "ok"}
                   (update-vals constats #(get % "v"))))))))))
