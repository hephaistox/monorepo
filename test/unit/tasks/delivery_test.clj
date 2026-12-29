(ns tasks.delivery-test
  "The link between the page on delivery and the requirements."
  (:require
   [clojure.test   :refer [deftest is testing]]
   [tasks.delivery :as sut]))

(def ^:private header "| Section | Règle | Exigences |\n| --- | --- | --- |\n")

(deftest findings-test
  (testing "REQ-DOC-006: every section has a requirement, every requirement exists"
    (let [defined {nil #{"REQ-A-1"}
                   "socle" #{"REQ-B-1"}
                   "unread" nil}
          findings #(sut/findings "# T\n## One\n## Two\n" (str header %) defined)]
      (is (empty? (findings
                   "| One | r | `REQ-A-1`, `socle:REQ-B-1` |\n| Two | s | `unread:REQ-C-1` |")))
      (is (= ["section without requirement: Two"
              "section not in the page: Three"
              "rule without requirement: s"
              "requirement that does not exist: other:REQ-A-1"
              "requirement that does not exist: socle:REQ-A-1"]
             (findings
              "| One | r | `socle:REQ-A-1` |\n| Three | s | |\n| One | t | `other:REQ-A-1` |"))))))

(deftest details-test
  (testing
    "REQ-DOC-006: a requirement on delivery is linked to a rule, or declared as a detail with its reason"
    (let [defined {nil #{"REQ-PPG-1" "REQ-PPG-2" "REQ-VUE-1"}
                   "auto-build" #{"REQ-SHP-1" "REQ-QUA-1"}}
          findings #(sut/findings "## One\n"
                                  (str header
                                       "| One | r | `REQ-PPG-1` |\n\n## Details\n\n"
                                       "| Requirement | Why |\n| --- | --- |\n"
                                       %)
                                  defined)]
      (is (empty? (findings "| `REQ-PPG-2` | speed |\n| `auto-build:REQ-SHP-1` | text |")))
      (is (= ["requirement that does not exist: REQ-PPG-3"
              "requirement on delivery, neither in a rule nor in the details: REQ-PPG-2"
              "detail without reason: auto-build:REQ-SHP-1"]
             (findings "| `REQ-PPG-3` | gone |\n| `auto-build:REQ-SHP-1` | |"))))))

(deftest page-test
  (testing "REQ-DOC-006: the page of the monorepo; bb delivery-check reads the socle too"
    (is (empty? (sut/findings (slurp sut/page)
                              (slurp sut/trace)
                              (assoc (sut/local-definitions ".") "socle" nil))))
    (is (< 1 (count (sut/sections (slurp sut/page)))))))
