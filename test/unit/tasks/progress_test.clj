(ns tasks.progress-test
  "Where the projects are on their way to production, from what git and GitHub say."
  (:require
   [clojure.string]
   [clojure.test   :refer [deftest is testing]]
   [tasks.progress :as sut]))

(def ^:private config
  {:sites ["site"]
   :used-from-branch ["socle"]
   :target-branches {"app" "la"}})

(deftest kind-of-test
  (testing "REQ-VUE-004 The way to production depends on the kind of project"
    (is (= [:application :site :library :branch]
           (map #(sut/kind-of config %) ["app" "site" "lib" "socle"])))))

(deftest last-version-test
  (testing "REQ-VUE-004 The version in production is the highest one, not a release candidate"
    (is (= "0.10.0" (sut/last-version ["0.9.1" "0.10.0" "0.11.0-rc.1" "demo-v1.0.0"])))
    (is (nil? (sut/last-version ["0.0.8-rc.1"])))))

(defn- run-of
  "A run of `workflow`, over at `end` when it has a `conclusion`."
  [workflow conclusion end]
  {:workflowName workflow
   :status (if conclusion "completed" "in_progress")
   :conclusion conclusion
   :createdAt "2026-01-01T10:00:00Z"
   :updatedAt end})

(def ^:private at-1 "2026-01-01T10:01:00Z")
(def ^:private at-2 "2026-01-01T10:02:00Z")

(deftest step-test
  (testing "REQ-VUE-004 the checks are over when the last one is, a failed or running one is named"
    (is (= {:state :ok
            :at at-2}
           (sut/step ["A" "B"] [(run-of "A" "success" at-1) (run-of "B" "success" at-2)])))
    (is (= {:state :failed
            :names ["A"]}
           (sut/step ["A" "B"] [(run-of "A" "failure" at-1) (run-of "B" "success" at-2)])))
    (is (= {:state :running
            :names ["B"]}
           (sut/step ["A" "B"] [(run-of "A" "success" at-1) (run-of "B" nil at-2)])))
    (is (= {:state :missing
            :names ["A"]}
           (sut/step ["A"] []))))
  (testing
    "REQ-VUE-004 confirmed on the branch it reached, a commit keeps the time of its first success"
    (is (= {:state :ok
            :at at-1}
           (sut/step ["A"]
                     [(run-of "A" "success" at-1)
                      (assoc (run-of "A" nil at-2) :createdAt "2026-01-01T10:01:30Z")])))))

(deftest others-test
  (testing
    "REQ-VUE-004 what nothing waits for is apart, without the deployment nor what did not run"
    (is (= {:state :running
            :names ["CodeQL"]}
           (sut/others ["A"]
                       [(run-of "A" "success" at-1)
                        (run-of "CodeQL" nil at-1)
                        (run-of "Deploy" "success" at-1)
                        (run-of "Dependabot merge" "skipped" at-1)])))
    (is (nil? (sut/others ["A"] [(run-of "A" "success" at-1)])))))

(deftest deployment-test
  (testing "REQ-VUE-004 the last deployment of the commit, as Clever tells it"
    (let [entry (fn [action state commit date]
                  {:action action
                   :state state
                   :commit commit
                   :date date})
          activity [(entry "DEPLOY" "FAIL" "a" 1)
                    (entry "DEPLOY" "OK" "a" 2)
                    (entry "UNDEPLOY" "OK" nil 3)
                    (entry "DEPLOY" "WIP" "b" 4)
                    (entry "DEPLOY" "CANCELLED" "c" 5)]]
      (is (= [{:state :ok
               :at 2}
              {:state :running
               :at 4}
              {:state :failed
               :at 5}
              nil]
             (map #(sut/deployment activity %) ["a" "b" "c" "d"])))))
  (testing "REQ-VUE-004 production is found by the name of the trial environment"
    (is (= ["app" nil nil] (map sut/production-name ["app-la" "app" nil])))))

(deftest question-test
  (testing "REQ-VUE-004 one question for all the projects"
    (let [q (sut/question [{:name "a"
                            :heads ["h1" "h2"]}
                           {:name "b"
                            :heads ["h3"]}
                           {:name "c"}])]
      (is (= ["p0:repository(owner:\"hephaistox\",name:\"a\")"
              "p1:repository(owner:\"hephaistox\",name:\"b\")"
              "p2:repository(owner:\"hephaistox\",name:\"c\")"]
             (re-seq #"p\d:repository\([^)]*\)" q)))
      (is (= ["h1" "h2" "h3"] (map second (re-seq #"object\(oid:\"([^\"]+)\"" q))))
      (is (= (count (filter #{\{} q)) (count (filter #{\}} q)))))))

(deftest answers-test
  (let [suite {:status "COMPLETED"
               :conclusion "SUCCESS"
               :branch {:name "main"}
               :workflowRun {:url "u"
                             :event "push"
                             :createdAt at-1
                             :updatedAt at-2
                             :workflow {:name "A"}}}
        commit (fn [sha & suites]
                 {:oid sha
                  :checkSuites {:nodes suites}})
        answer {:data {:p0 {:main {:target (commit "m" suite {:status "QUEUED"})}
                            :la nil
                            :h0 nil
                            :h1 (commit "h" (assoc suite :status "IN_PROGRESS" :conclusion nil))
                            :tags {:nodes [{:name "1.0.0"
                                            :target {:oid "t"
                                                     :tagger {:date at-1}
                                                     :target {:oid "c"}}}
                                           {:name "0.9.0"
                                            :target {:oid "d"
                                                     :committedDate at-2}}]}}
                       :p1 nil}
                :errors [{:path ["p1"]
                          :message "not found"}]}
        [a b] (sut/answers [{:name "a"
                             :heads ["not pushed" "h"]}
                            {:name "b"}]
                           answer)]
    (testing "REQ-VUE-004 the branches, the tags on the commit they name, the workflows by commit"
      (is (= {"main" "m"} (:branches a)))
      (is (= {"1.0.0" "c"
              "0.9.0" "d"}
             (:tags a)))
      (is (= {"1.0.0" at-1
              "0.9.0" at-2}
             (:tagged a))
          "the time of the tag, or of its commit")
      (is (= {:state :ok
              :at at-2}
             (sut/step ["A"] (get-in a [:runs "m"]))))
      (is (= 1 (count (get-in a [:runs "m"]))) "the check of another tool is not a workflow")
      (is (= {:state :running
              :names ["A"]}
             (sut/step ["A"] (get-in a [:runs "h"])))))
    (testing "REQ-VUE-004 a project not found, or GitHub not answering, is told"
      (is (= {:error "not found"} b))
      (is (= [{:error "rate limit"}] (sut/answers [{:name "a"}] {:message "rate limit"}))))))

(def ^:private base
  {:kind :application
   :sha "0123456789"
   :at at-1
   :local 0
   :branch "la"
   :target "la"
   :pushed at-1
   :checks {:state :ok
            :at at-2}
   :arrived? true
   :ahead 3})

(def ^:private h1 (sut/hour at-1))
(def ^:private h2 (sut/hour at-2))

(defn- prod-cell
  "The cell of production of [[base]] with `state`."
  [state]
  (get (zipmap (rest sut/columns) (sut/cells (merge base state))) "prod"))

(deftest cells-test
  (testing "REQ-VUE-004 an application, a step each, and what waits for production"
    (is (= ["0123456" "+2" h1 (str "✓ " h2) "la" "▶" (str "▶ " h1) "3 waiting" ""]
           (sut/cells (assoc base
                             :local 2
                             :others {:state :running
                                      :names ["CodeQL"]}
                             :la {:state :running
                                  :at at-1}))))
    (is (= (str "✓ " h2)
           (prod-cell {:prod {:state :ok
                              :at at-1
                              :over at-2}}))))
  (testing "REQ-VUE-004 a check that fails, the branch not reached"
    (is (= ["✗" "-"]
           (take 2
                 (drop 3
                       (sut/cells (assoc base
                                         :arrived? false
                                         :checks {:state :failed
                                                  :names ["Audit"]})))))))
  (testing "REQ-VUE-004 a site is tried on the computer, a library has a version"
    (is (= ["-" "3 waiting" ""] (take-last 3 (sut/cells (assoc base :kind :site)))))
    (is (= "▶ local" (nth (sut/cells (assoc base :kind :site :la-address "http://localhost:1")) 6))
        "tried on this computer")
    (is (= "-" (prod-cell {:ahead 0})) "nothing waits")
    (is (= [["4 waiting" "1.0.0"] [(str "✓ " h1) "1.0.0"] ["main" ""]]
           (map #(take-last 2
                            (sut/cells (merge base
                                              {:kind :library
                                               :target "main"}
                                              %)))
                [{:version "1.0.0"
                  :ahead 4}
                 {:version "1.0.0"
                  :ahead 0
                  :prod {:state :ok
                         :at at-1}}
                 {:version nil
                  :ahead 0}]))
        "what waits is told as for an application, the version is apart"))
  (testing "REQ-VUE-004 a project used from its branch is delivered once there"
    (is (= [(str "✓ " h2) "-"]
           (map #(prod-cell (assoc % :kind :branch :ahead 0))
                [{:prod {:state :ok
                         :at at-2}}
                 {:arrived? false}])))))

(deftest served?-test
  (testing "REQ-VUE-004 the site is told as being tried only when its server answers"
    (with-open [server (java.net.ServerSocket. 0 1 (java.net.InetAddress/getByName "127.0.0.1"))]
      (let [address (str "http://127.0.0.1:" (.getLocalPort server))]
        (is (sut/served? address))
        (.close server)
        (is (not (sut/served? address)))))))

(deftest links-test
  (let [gh "https://github.com/hephaistox/app"
        app (assoc base :name "app" :address "https://app.fr" :la-address "https://la.app")
        by-column (fn [state] (zipmap (into ["project"] (rest sut/columns)) (sut/links state)))]
    (testing
      "REQ-VUE-004 each cell has its link, the trial environment and production to their site"
      (let [urls (by-column (assoc app :prod {:state :ok}))]
        (is (= [gh (str gh "/commit/0123456789") nil "https://la.app" "https://app.fr"]
               (map urls ["project" "commit" "here" "la" "prod"])))
        (is (= (count sut/columns) (count (sut/links app)) (inc (count (sut/cells app)))))))
    (testing "REQ-VUE-004 what waits leads to its commits, a version to its tag"
      (is (= (str gh "/compare/main...la") (get (by-column app) "prod")))
      (is (= (str gh "/compare/main...la") (get (by-column (assoc app :kind :site)) "prod")))
      (let [lib (assoc app :kind :library :target "main" :version "1.0.0")
            tag (str gh "/releases/tag/1.0.0")]
        (is (= [(str gh "/compare/1.0.0...main") tag] (map (by-column lib) ["prod" "version"])))
        (is (= tag (get (by-column (assoc lib :ahead 0)) "prod")))
        (is (= (str gh "/tree/main")
               (get (by-column (dissoc lib :version)) "prod")
               (get (by-column (assoc app :kind :branch :target "main")) "prod")))))
    (testing "REQ-VUE-004 what failed leads to its last run"
      (is (= "u2"
             (get (by-column (assoc app
                                    :checks {:state :failed
                                             :names ["Audit"]}
                                    :runs [{:workflowName "Audit"
                                            :createdAt at-2
                                            :url "u2"}
                                           {:workflowName "Audit"
                                            :createdAt at-1
                                            :url "u1"}
                                           {:workflowName "Links"
                                            :createdAt at-2
                                            :url "u3"}]))
                  "checks"))))
    (testing "REQ-VUE-004 production that failed leads to its deployment, not to the site"
      (let [run (fn [at conclusion url]
                  {:workflowName "Deploy"
                   :createdAt at
                   :conclusion conclusion
                   :url url})
            prod #(get (by-column (assoc app :prod {:state %1} :runs %2)) "prod")
            runs [(run at-1 "failure" "logs") (run at-2 "success" "u")]]
        (is (= "logs" (prod :failed runs)))
        (is (= "https://app.fr" (prod :ok runs)))
        (is (= "https://app.fr" (prod :failed [])) "GitHub tells no deployment")))
    (testing "REQ-VUE-004 the logs are those of the job that failed"
      (is (= "j2"
             (sut/failed-job [{:conclusion "success"
                               :html_url "j1"}
                              {:conclusion "failure"
                               :html_url "j2"}])))
      (is (nil? (sut/failed-job [{:conclusion "cancelled"
                                  :html_url "j1"}]))))
    (testing "REQ-VUE-004 a project that can't be read leads to its page"
      (is (= [gh]
             (sut/links {:name "app"
                         :error "no"}))))))

(deftest linked-table-test
  (testing "REQ-VUE-004 the links do not move the columns, an empty cell has none"
    (let [rows [["-" "" "x"] ["bcd" "y" "z"]]
          lines (sut/table rows [["u1" "u2" nil] nil])]
      (is (= "\u001b]8;;u1\u001b\\-\u001b]8;;\u001b\\       x" (first lines)))
      (is (= (sut/table rows)
             (map #(clojure.string/replace % #"\u001b]8;;[^\u001b]*\u001b\\" "") lines))))))

(deftest colored-test
  (testing "REQ-VUE-004 what runs stands out, its time with it"
    (is (= "\u001b[32m✓\u001b[0m 10:02  \u001b[1;30;43m▶ 10:05\u001b[0m  \u001b[1;30;43m▶\u001b[0m"
           (sut/colored "✓ 10:02  ▶ 10:05  ▶")))))

(deftest notes-test
  (testing "REQ-VUE-004 what failed, what runs is named under the table"
    (is (= ["failed: Audit" "running: CodeQL" "at the root: 2 to deliver"]
           (sut/notes (assoc base
                             :checks {:state :failed
                                      :names ["Audit"]}
                             :others {:state :running
                                      :names ["CodeQL"]}
                             :works [{:chantier "file"
                                      :commits 3}
                                     {:commits 2}]))))
    (is (= ["no"] (sut/notes {:error "no\nmore"})))
    (is (empty? (sut/notes base)))))

(deftest chantiers-test
  (let [runs-of {"pushed1" [(assoc (run-of "A" "failure" at-2) :url "run")]
                 "arrived1" [(run-of "A" "success" at-2)]
                 "new1" []}
        work (fn [chantier head commits]
               (sut/followed {:chantier chantier
                              :head head
                              :commits commits}
                             ["A"]
                             "arrived1"
                             runs-of))
        states [["build"
                 {:name "auto-build"
                  :target "main"
                  :works [(assoc (work "one" "local1" 3) :dirty 2) (work "two" "pushed1" 1)]}]
                ["app"
                 {:name "app"
                  :target "la"
                  :works [(work "one" "arrived1" 2) (work "two" "new1" 4) (work "empty" "x" 0)]}]
                ["root"
                 {:name "root"
                  :error "no"
                  :works [{:chantier "one"
                           :head "x"
                           :branch "elsewhere"
                           :dirty 1
                           :commits 0}
                          {:commits 9}]}]
                ["idle"
                 {:name "idle"
                  :target "main"
                  :works [(work "one" "x" 0)]}]]
        lines (sut/chantier-lines ["empty" "one" "two"] states false)]
    (testing
      "REQ-VUE-007 a line for each chantier open: its projects having work, with their branch, then the step reached, and the others counted"
      (is
       (=
        [""
         "Chantiers"
         "empty  nothing to deliver, it can be closed"
         (str
          "one    build (one) +3, 2 not committed; app (one) ✓ la; root (elsewhere) 1 not committed; 1 without work")
         (str "two    build (two) ✗ checks; app (two) +4")]
        lines)))
    (testing "REQ-VUE-007 a step leads to GitHub, the one that failed to its run"
      (is (some #(clojure.string/includes? % "]8;;run") (sut/chantier-lines ["two"] states true))))
    (testing "REQ-VUE-007 without a chantier, nothing"
      (is (nil? (sut/chantier-lines [] states false))))))

(deftest width-test
  (testing "REQ-VUE-004 a line holds in a terminal of 100 characters"
    (is (>= 100
            (apply max
                   (count sut/legend)
                   (count sut/prod-legend)
                   (map count
                        (sut/table [(into ["auto-network-design"]
                                          (sut/cells (assoc base
                                                            :local 12
                                                            :others (:checks base)
                                                            :la (:checks base)
                                                            :version "2026.12.2"
                                                            :ahead 100)))
                                    sut/columns])))))))

(deftest late-test
  (testing "REQ-VUE-004 a command that never answers is stopped, and told apart from one that fails"
    (let [start (System/currentTimeMillis)
          e (try (sut/call "." 200 ["sleep" "20"]) (catch Exception e e))]
      (is (sut/late? e))
      (is (= "sleep does not answer" (ex-message e)))
      (is (> 10000 (- (System/currentTimeMillis) start)))
      (is (sut/late? (java.util.concurrent.ExecutionException. e)) "asked in another thread"))
    (is (not (sut/late? (ex-info "no" {})))))
  (testing "REQ-VUE-004 one that answers in time gives its answer, a failure included"
    (is (= {:exit 3
            :out "a"
            :err "b"}
           (select-keys (sut/call "." 10000 ["sh" "-c" "printf a; printf b >&2; exit 3"])
                        [:exit :out :err]))))
  (testing "REQ-VUE-004 the table that stays tells since when"
    (is (=
         "gh does not answer since 17:04:09, the table is the one read then, asked again every 10 s"
         (sut/stale "gh does not answer" (java.time.LocalTime/of 17 4 9))))
    (is (= "gh does not answer, asked again every 10 s" (sut/stale "gh does not answer" nil)))))

(deftest ordered-test
  (testing "REQ-VUE-004 the projects are in the order of a delivery, to be read downwards"
    (is (= ["auto-socle" "z-build" "core" "app"]
           (sut/ordered {"app" #{"core" "z-build"}
                         "core" #{"z-build"}}
                        ["app" "auto-socle" "core" "z-build"])))))

(deftest table-test
  (testing "REQ-VUE-004 one line by project, a project that can't be read included"
    (is (= ["a    -              x" "bcd  can't be read"]
           (sut/table [["a" "-" "x" ""] (into ["bcd"] (sut/cells {:error "no\nmore"}))])))))
