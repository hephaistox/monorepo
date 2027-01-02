(ns tasks.la-test
  "The order of several deliveries, and what stops."
  (:require
   [babashka.classpath :as classpath]
   [babashka.fs        :as fs]
   [babashka.process   :as p]
   [clojure.edn        :as edn]
   [clojure.string     :as str]
   [clojure.test       :refer [deftest is testing]]
   [tasks.la           :as sut])
  (:import (java.util.concurrent CountDownLatch TimeUnit)))

(def ^:private graph
  {"core" #{"build"}
   "vigie" #{"build"}
   "opti" #{"core"}
   "agora" #{"core"}})

(def ^:private order ["build" "core" "vigie" "agora" "opti"])

(deftest deliver-all-test
  (testing
    "REQ-PPG-020: the projects a same one unlocks are delivered at the same time, on its commit"
    (let [waves {"core" (CountDownLatch. 2)
                 "opti" (CountDownLatch. 2)}
          meet #(let [latch (waves %)]
                  (.countDown latch)
                  (.await latch 5 TimeUnit/SECONDS))
          given (atom {})]
      (is (= (zipmap order (repeat :delivered))
             (sut/deliver-all! graph
                               order
                               {}
                               (fn [repo shas pushed! _]
                                 (swap! given assoc repo shas)
                                 (let [met? (case repo
                                              ("core" "vigie") (meet "core")
                                              ("opti" "agora") (meet "opti")
                                              true)]
                                   (pushed! (str repo "-sha"))
                                   (if met? :delivered :failed))))))
      (is (= {"build" {}
              "core" {"build" "build-sha"}
              "vigie" {"build" "build-sha"}
              "opti" {"core" "core-sha"}
              "agora" {"core" "core-sha"}}
             @given))))
  (testing "REQ-PPG-016: one refused once pushed stops those depending on it, not the others"
    (is
     (= {"build" :delivered
         "core" :failed
         "vigie" :delivered
         "opti" :skipped
         "agora" :skipped}
        (sut/deliver-all! graph
                          order
                          {}
                          (fn [repo _ pushed! stopped?]
                            (pushed! repo)
                            (case repo
                              "core" :failed
                              ("opti" "agora") (loop [n 0]
                                                 (cond
                                                   (stopped?) :skipped
                                                   (< 500 n) :delivered
                                                   :else (do (Thread/sleep 10) (recur (inc n)))))
                              :delivered))))))
  (testing "REQ-PPG-007: one failing without a push leaves those depending on it not started"
    (let [started (atom #{})]
      (is (= {"build" :failed
              "core" :skipped}
             (sut/deliver-all!
              graph
              ["build" "core"]
              {}
              (fn [repo _ _ _] (swap! started conj repo) (throw (ex-info "no" {}))))))
      (is (= #{"build"} @started)))))

(deftest follow-test
  (with-redefs [sut/poll-ms 10]
    (let [told (str (fs/path (fs/create-temp-dir) "told"))
          pushed (atom [])
          follow (fn [stopped? script]
                   (sut/follow! (p/process {} "sh" "-c" script "sh" told)
                                told
                                #(swap! pushed conj %)
                                (constantly stopped?)))]
      (testing "REQ-PPG-016: the commit is told once, while the delivery goes on"
        (is (= :delivered (follow false "printf abc > \"$1\"; sleep 0.2")))
        (is (= ["abc"] @pushed)))
      (testing "REQ-PPG-007: a delivery that ends badly has failed"
        (is (= :failed (follow false "exit 1"))))
      (testing "REQ-PPG-016: it is stopped with the one it depends on"
        (is (= :skipped (follow true "sleep 20")))))))

(deftest site-test
  (with-redefs [sut/poll-ms 10]
    (let [dir (fs/create-temp-dir)
          deliver (fn [script site?]
                    (let [log (str (fs/path dir "log"))]
                      (with-redefs [sut/start-la! (fn [_ _ _ log]
                                                    (p/process {:out (fs/file log)
                                                                :err :out}
                                                               "sh"
                                                               "-c"
                                                               script))]
                        [(sut/deliver! {:log log
                                        :told (str (fs/path dir "told"))
                                        :site? site?
                                        :address "http://a"}
                                       (constantly nil)
                                       (constantly false))
                         (sut/not-started (slurp log))])))
          refused
          "echo '! la has it, but it could not be tried here: try it by `bb local`'; exit 1"]
      (testing
        "REQ-CHA-005: a static site started by its delivery is stopped at once, nobody is waited for"
        (is (= [:delivered nil]
               (deliver "echo On this computer: bb local; echo http://a; read -r _ || exit 1"
                        true))))
      (testing "REQ-CHA-024: one that does not start is delivered, and why is told"
        (let [[result reason] (deliver refused true)]
          (is (= :delivered result))
          (is (re-find #"could not be tried here" reason))))
      (testing "REQ-CHA-024: one GitHub refuses has failed"
        (is (= [:failed nil] (deliver "echo Commit validation fails; exit 1" true)))
        (is (= :failed (first (deliver refused false)))))
      (fs/delete-tree dir))))

(defn- wait-until [f] (loop [n 200] (or (f) (when (pos? n) (Thread/sleep 50) (recur (dec n))))))

(def ^:private interrupted-program
  "Delivers, in the directory given: `pushed` once it is pushed, `tests` before, and `last`, that waits for both."
  '(let
    [dir (first *command-line-args*) path #(str dir "/" %)]
    (tasks.la/deliver-all!
     {"last" #{"pushed" "tests"}}
     ["pushed" "tests" "last"]
     {:on-interrupt (partial
                     tasks.la/tell-interrupted!
                     {:normalln println
                      :title println})}
     (fn
      [repo _ pushed! stopped?]
      (tasks.la/deliver!
       {:args []
        :dir dir
        :env {"REPO" repo}
        :log (path (str repo ".log"))
        :told (path (str repo ".told"))}
       pushed!
       stopped?)))
    (println "said after")))

(defn- deliver-in
  "Starts the [[interrupted-program]] in `dir`. Returns its process, once both deliveries run."
  [dir]
  (spit
   (str (fs/path dir "bb.edn"))
   (pr-str '{:tasks {la (do
                         (when (= "pushed" (System/getenv "REPO")) (spit "pushed.told" "abc"))
                         (spit (str (System/getenv "REPO") ".ready") "")
                         (shell "sleep 60"))}}))
  (let [running (p/process {:out (fs/file dir "out")
                            :err :out}
                           "bb"
                           "-cp"
                           (classpath/get-classpath)
                           "-e"
                           (str "(require 'tasks.la)" (pr-str interrupted-program))
                           (str dir))]
    (is (wait-until #(every? (fn [r] (fs/exists? (fs/path dir (str r ".ready"))))
                             ["pushed" "tests"])))
    running))

(defn- deliveries
  "The processes of the deliveries of `dir` still there."
  [dir]
  (for [f (fs/glob dir "*.run")
        :let [handle (.orElse (java.lang.ProcessHandle/of (:pid (edn/read-string (slurp (str f)))))
                              nil)]
        :when (and handle (.isAlive ^java.lang.ProcessHandle handle))]
    handle))

(deftest interrupted-test
  (testing
    "REQ-CHA-025: interrupted, the command stops all it started, and tells where each project is"
    (let [dir (fs/create-temp-dir)
          running (deliver-in dir)]
      (.destroy ^Process (:proc running))
      (let [out (do @running (slurp (str (fs/path dir "out"))))]
        (is (empty? (deliveries dir)))
        (is (str/includes? out "pushed - pushed, its delivery is not finished"))
        (is (str/includes? out "tests - started, nothing is pushed"))
        (is (str/includes? out "last - not started"))
        (is (not (str/includes? out "said after"))))
      (fs/delete-tree dir)))
  (testing
    "REQ-CHA-025: what a command killed left is stopped by the next one, not what another one still runs"
    (let [dir (fs/create-temp-dir)
          running (deliver-in dir)]
      (is (= [] (sut/stop-left! dir)))
      (.destroyForcibly ^Process (:proc running))
      (is (wait-until #(not (p/alive? running))))
      (is (= 2 (count (deliveries dir))))
      (is (= ["pushed.log" "tests.log"] (map fs/file-name (sut/stop-left! dir))))
      (is (empty? (deliveries dir)))
      (fs/delete-tree dir))))
