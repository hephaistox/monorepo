(ns tasks.spec-decisions-test
  "The decisions of the specs of a project, and the opinions written above them."
  (:require
   [auto-build.tasks.spec-choices :as spec-choices]
   [babashka.fs                   :as fs]
   [clojure.string                :as str]
   [clojure.test                  :refer [deftest is testing]]
   [tasks.spec-decisions          :as sut]))

(def ^:private prd
  "prd \"P\" {
  // a comment with \"a quote
  constraint \"C\" {
    statement \"Une { accolade\"
  }

  feature FEAT-001 \"F\" {
    summary \"S
             suite\"
    value-proposition \"V\"
    status proposed
    non-goals {
      \"rien\"
    }
  }
}
")

(def ^:private arch
  "architecture A {
    container Web :: \"Le serveur\"
        technology \"Clojure\" {
      component Route :: \"Les adresses\" {
        provides P
      }
    }
}
")

(deftest read-file-test
  (testing "REQ-DEC-004: what is decided, with its statement and why"
    (let [[c f] (sut/read-file "specs/p.prd" prd)]
      (is (= ["constraint" "C" "Une { accolade" 3] ((juxt :k :titre :enonce :ligne) c)))
      (is (= ["FEAT-001" "S suite" [["Pourquoi" "V"] ["Exclu" "rien"] ["État" "proposed"]]]
             ((juxt :nom :enonce :champs) f)))))
  (testing "REQ-DEC-004: a container is judged without its components"
    (let [[web route :as all] (sut/read-file "a.arch" arch)]
      (is (= ["Web" "Route"] (map :nom all)))
      (is (= "Le serveur" (:enonce web)))
      (is (not (str/includes? (:texte web) "Route")))
      (is (str/ends-with? (:texte route) "}"))))
  (testing "REQ-DEC-004: the specs of the monorepo, each requirement once"
    (doseq [f (fs/glob "specs" "*.{prd,sysreq}")
            :let [found (sut/read-file (str f) (slurp (str f)))]]
      (is (seq found))
      (is (apply distinct? (map :id found)))
      (is (every? :enonce found)))))

(deftest write-opinions-test
  (let [[c f] (sut/read-file "p.prd" prd)
        avis {:verdict :refus
              :le "2026-12-26"
              :lu (:h f)
              :commentaire "à\nrevoir"}
        [text outcomes] (sut/write-opinions "p.prd" prd [[(:id f) avis]])
        reread (sut/read-file "p.prd" text)]
    (testing "REQ-DEC-005: the opinion is above the decision, read back, and nothing else changes"
      (is (= {(:id f) :written} outcomes))
      (is (= {:verdict "refus"
              :le "2026-12-26"
              :lu (:h f)
              :commentaire "à revoir"}
             (:avis (second reread))))
      (is (= (map (juxt :id :h) [c f]) (map (juxt :id :h) reread)))
      (is (= prd (str/replace text #"(?m)^ *// avis : .*\n" ""))))
    (testing "REQ-DEC-005: another opinion replaces it"
      (is (= [text {(:id f) :same}]
             (sut/write-opinions "p.prd" text [[(:id f) avis]])))
      (is (= 1
             (count (re-seq #"// avis"
                            (first (sut/write-opinions "p.prd"
                                                       text
                                                       [[(:id f)
                                                         (assoc avis :verdict :accord)]])))))))
    (testing "REQ-DEC-003: a decision that is not the one judged is left alone"
      (is (= [prd {(:id c) :changed}]
             (sut/write-opinions "p.prd" prd [[(:id c) (assoc avis :lu "0123456789ab")]]))))))

(deftest choice-test
  (testing "REQ-DEC-006: a constraint, a question, a requirement telling who decided it"
    (is (spec-choices/choice? "constraint" ""))
    (is (spec-choices/choice? "open-question" ""))
    (is (spec-choices/choice? "requirement" "source \"Décision de l'éditeur, 2026-12-02\""))
    (is (spec-choices/choice? "requirement" "décisions\n  d'Anthony Caumond du 2026-12-23"))
    (is (spec-choices/choice? "requirement" ":: \"Décidé le 2026-12-25\""))
    (is (not (spec-choices/choice?
              "requirement"
              "la décision de l'utilisateur ; une décision d'allocation ; les tranches")))
    (is (not (spec-choices/choice? "component" "Décision de l'éditeur")))))
