(ns tasks.latest-test
  (:require
   [auto-build.os.cmd :as build-cmd]
   [babashka.fs       :as fs]
   [clojure.edn       :as edn]
   [clojure.string    :as str]
   [clojure.test      :refer [deftest is testing]]
   [tasks.latest      :as sut]))

(defn- git
  [dir & args]
  (let [{:keys [status out-stream]}
        (build-cmd/as-string (into ["git"] (map build-cmd/quote-arg) args) dir)]
    (assert (= :success status) (str "git " (str/join " " args)))
    out-stream))

(defn- temp-dir [] (str (fs/create-temp-dir)))

(defn- repo-with-main
  "A bare repo whose `main` has one commit. Returns `[url sha]`."
  []
  (let [work (temp-dir)
        bare (str (fs/path (temp-dir) "lib.git"))]
    (git work "init" "-q" "-b" "main")
    (git work
         "-c"
         "user.name=t" "-c"
         "user.email=t@example.invalid" "commit"
         "-q" "--allow-empty"
         "-m" "init")
    (git "." "clone" "-q" "--bare" work bare)
    [bare (first (git work "rev-parse" "HEAD"))]))

(defn- printers
  [printed]
  (into {:uri-str #(str "`" % "`")}
        (map (fn [k] [k (fn [& texts] (swap! printed conj [k (str/join " " texts)]))])
             [:normalln :errorln :subtitle :title])))

(defn- app
  "A temporary project with `deps-edn` and `bb`."
  [deps-edn bb]
  (let [dir (temp-dir)]
    (spit (str (fs/path dir "deps.edn")) (pr-str deps-edn))
    (spit (str (fs/path dir "bb.edn")) (pr-str bb))
    dir))

(defn- read-edn [dir file] (edn/read-string (slurp (str (fs/path dir file)))))

(deftest remote-test
  (let [[url sha] (repo-with-main)
        dir (app {:deps {'com.github.hephaistox/lib {:git/sha "old"
                                                     :git/url url}
                         'org.clojure/clojure {:mvn/version "1.12.0"}}
                  :aliases {:x {:extra-deps {'com.github.hephaistox/lib-local {:local/root "../lib"
                                                                               :hephaistox/url
                                                                               url}}}}}
                 {:deps {'com.github.hephaistox/tool {:git/sha "old"
                                                      :git/url url}}})
        printed (atom [])]
    (sut/move-to-latest (printers printed) true dir)
    (testing "REQ-BAS-007: deps.edn dependencies are pinned on the latest commit of main"
      (is (= {:git/sha sha
              :git/url url}
             (get-in (read-edn dir "deps.edn") [:deps 'com.github.hephaistox/lib])))
      (is (= {:git/sha sha
              :git/url url
              :hephaistox/url url}
             (get-in (read-edn dir "deps.edn")
                     [:aliases :x :extra-deps 'com.github.hephaistox/lib-local]))
          "A local dependency is pinned too")
      (is (= {:mvn/version "1.12.0"}
             (get-in (read-edn dir "deps.edn") [:deps 'org.clojure/clojure]))
          "Other dependencies are left as is"))
    (testing
      "REQ-BAS-007, REQ-BAS-012: bb.edn tooling dependencies are pinned on the latest commit of main"
      (is (= sha (get-in (read-edn dir "bb.edn") [:deps 'com.github.hephaistox/tool :git/sha]))))))

(deftest missing-sha-test
  (testing "REQ-BAS-008: a dependency whose commit can't be found is left as is, and told"
    (let [dep {:git/sha "old"}
          dir (app {:deps {'com.github.hephaistox/unknown-lib dep}} {:deps {}})
          printed (atom [])]
      (sut/move-to-latest (printers printed) false dir)
      (is (= dep (get-in (read-edn dir "deps.edn") [:deps 'com.github.hephaistox/unknown-lib])))
      (is (some (fn [[k text]] (and (= :errorln k) (str/includes? text "No local commit found")))
                @printed)))))

(deftest dep-url-test
  (is (= "https://github.com/hephaistox/auto-core.git"
         (sut/dep-url 'com.github.hephaistox/auto-core {:git/sha "x"})))
  (is (= "u" (sut/dep-url 'com.github.hephaistox/auto-web-cljc {:hephaistox/url "u"}))))

(deftest pinned-dep-test
  (is (= {:git/sha "s"
          :git/url "u"
          :deps/root "r"
          :hephaistox/url "u"
          :hephaistox/root "r"}
         (sut/pinned-dep {:local/root "../x"
                          :hephaistox/url "u"
                          :hephaistox/root "r"}
                         "s")))
  (is (= {:git/sha "s"} (sut/pinned-dep {:git/sha "old"} "s"))
      "No url is added: tools.deps reads it from a com.github coordinate"))
