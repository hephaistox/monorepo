(ns tasks.shared-test
  "`bb copy` on a temporary monorepo."
  (:require
   [auto-build.tasks.copy         :as build-copy]
   [babashka.fs                   :as fs]
   [clojure.test                  :refer [deftest is testing]]
   [clojure.test.check            :as tc]
   [clojure.test.check.generators :as gen]
   [clojure.test.check.properties :as prop]
   [tasks.common                  :refer [auto-build-dir]]
   [tasks.shared                  :as sut]))

(deftest copy-test
  (testing
    "REQ-OTL-006, REQ-PPG-014: the shared files come from the auto-build pinned, not from the directory beside; the versions only the monorepo sets are kept, and nothing else changes"
    (let [root (str (fs/create-temp-dir))
          file (fn [& path] (str (apply fs/path root path)))
          versions ".github/tool-versions.env"
          script ".github/scripts/integrate.sh"]
      (doseq [[f content] {"ext_src.edn" (pr-str {'com.github.hephaistox/auto-build
                                                  {:files [versions script]}})
                           versions "BB_VERSION=0\nOWN_VERSION=7\n"
                           "auto_build/.github/tool-versions.env" "BB_VERSION=late\n"
                           "kept.txt" "kept"}]
        (fs/create-dirs (fs/parent (file f)))
        (spit (file f) content))
      (sut/copy! root)
      (is (= (str (slurp (str (fs/path auto-build-dir versions))) "OWN_VERSION=7\n")
             (slurp (file versions))))
      (is (= (slurp (str (fs/path auto-build-dir script))) (slurp (file script))))
      (is (fs/executable? (file script)))
      (is (= "kept" (slurp (file "kept.txt"))) "What the links stand for is not deleted"))))

(deftest own-versions-property-test
  (testing
    "REQ-PPG-014: whatever the versions, each one only the project sets is kept, the shared ones are taken"
    (let [env-file (gen/fmap #(apply str (for [[i v] %] (str "V" i "_VERSION=" v "\n")))
                             (gen/map (gen/choose 0 9) (gen/choose 0 99)))
          versions #(into {} (map (comp vec rest)) (re-seq #"(?m)^(\w+)=(.*)$" %))
          {:keys [pass? shrunk]} (tc/quick-check
                                  200
                                  (prop/for-all [shared env-file own env-file]
                                                (= (merge (versions own) (versions shared))
                                                   (versions (build-copy/merge-env shared own)))))]
      (is pass? (pr-str (:smallest shrunk))))))
