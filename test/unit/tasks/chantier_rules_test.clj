(ns tasks.chantier-rules-test
  (:require
   [babashka.fs          :as fs]
   [babashka.process     :as p]
   [clojure.string       :as str]
   [clojure.test         :refer [deftest is testing]]
   [tasks.chantier-rules :as sut]
   [tasks.clones         :as clones]))

(defn- rule
  [id]
  (str "  " id " \"Title\" : ubiquitous\n    \"The project shall.\"\n    priority must\n"))

(defn- socle
  "The directory of a socle with two files: `socle_app.sysreq` includes `socle_all.sysreq`."
  []
  (let [dir (str (fs/create-temp-dir))]
    (spit (str (fs/path dir "socle_all.sysreq"))
          (str "// Inclut : rien\n" (rule "REQ-AAA-001") (rule "REQ-AAA-002")))
    (spit (str (fs/path dir "socle_app.sysreq"))
          (str "// Inclut : socle_all.sysreq\n" (rule "REQ-BBB-001")))
    dir))

(defn- registry
  [file & ids]
  {:adopte [file]
   :exigences {file (into {}
                          (map (fn [id] [id {:statut :tenue}]))
                          ids)}})

(defn- git
  [dir & args]
  (apply p/shell
         {:dir dir
          :out :string
          :err :string}
         "git"
         args))

(defn- commit!
  [dir reg]
  (when reg
    (fs/create-dirs (fs/path dir "specs"))
    (spit (str (fs/path dir "specs" "socle.edn")) (pr-str reg)))
  (git dir "add" "-A")
  (git dir "commit" "-q" "--allow-empty" "-m" "m"))

(defn- project
  "The clone of a project whose registry is `before` on its remote, then `after` in a commit not pushed."
  [root n before after]
  (let [dir (str (fs/path root "clones" n))
        remote (str (fs/path root "remotes" n))]
    (run! fs/create-dirs [dir remote])
    (git remote "init" "-q" "--bare" "-b" "main")
    (git dir "init" "-q" "-b" "main")
    (git dir "config" "user.name" "t")
    (git dir "config" "user.email" "t@t")
    (git dir "remote" "add" "origin" remote)
    (commit! dir before)
    (git dir "push" "-q" "origin" "main")
    (when after (commit! dir after))
    dir))

(deftest unclassified-test
  (let [dir (socle)]
    (testing "REQ-CHA-022: the rules of the files adopted, and of those they include"
      (is (= ["REQ-AAA-002" "REQ-BBB-001"]
             (sut/unclassified dir (registry "socle_app.sysreq" "REQ-AAA-001")))))
    (testing
      "REQ-CHA-022: a rule that does not apply, or a project without registry, blocks nothing"
      (is (empty? (sut/unclassified dir (registry "socle_all.sysreq" "REQ-AAA-001" "REQ-AAA-002"))))
      (is (empty? (sut/unclassified dir nil))))))

(deftest blocked-test
  (let [root (str (fs/create-temp-dir))
        late (registry "socle_all.sysreq" "REQ-AAA-001")
        done (registry "socle_all.sysreq" "REQ-AAA-001" "REQ-AAA-002")
        ready (project root "ready" late done)
        aside (project root "aside" late done)
        none (project root "none" nil nil)
        away (project root "away" late nil)
        config {:projects ["ready" "away"]}
        dirs {"ready" ready
              "aside" aside
              "none" none
              "monorepo" none}
        blocked (fn [delivered clone]
                  (with-redefs [clones/clone! clone]
                    (sut/blocked root config dirs delivered (socle))))]
    (testing
      "REQ-CHA-022: what is delivered counts as committed, a project left aside or out of the chantier as published"
      (is (= {:missing {"REQ-AAA-002" ["aside" "away"]}
              :unread []}
             (blocked #{"ready"} (fn [& _] away))))
      (is (= {"REQ-AAA-002" ["away"]} (:missing (blocked #{"ready" "aside"} (fn [& _] away))))))
    (testing "REQ-CHA-022: a project that can't be read is told, never taken as classified"
      (is (= ["away"] (:unread (blocked #{"ready" "aside"} (constantly nil))))))))

(deftest tell-blocked-test
  (let [told (atom [])
        tell #(sut/tell-blocked! {:errorln (fn [& ws] (swap! told conj (str/join " " ws)))} %)]
    (testing "REQ-CHA-022: the rules and the projects are named"
      (is (tell {:missing {"REQ-AAA-002" ["app" "lib"]}
                 :unread ["site"]}))
      (is (str/includes? (first @told) "REQ-AAA-002 - in app, lib"))
      (is (str/includes? (second @told) "site")))
    (testing "nothing to tell"
      (is (not (tell {:missing {}
                      :unread []}))))))
