(ns tasks.la-test
  "The order of several deliveries, and what stops."
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.test     :refer [deftest is testing]]
   [tasks.la         :as sut])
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

(deftest try-site-test
  (with-redefs [sut/poll-ms 10]
    (let [dir (fs/create-temp-dir)
          typed (java.util.concurrent.LinkedBlockingQueue.)
          told (atom [])
          site (fn [n script]
                 (let [log (str (fs/path dir n))]
                   [(p/process {:out (fs/file log)
                                :err :out}
                               "sh"
                               "-c"
                               script)
                    log]))
          serve "echo On this computer: bb local; echo http://a; read -r _ || exit 1; sleep 0.1"
          try! (fn [n [la log]]
                 (sut/try-site! la
                                log
                                {:address "http://a"
                                 :tell! #(do (swap! told conj [n (.size typed)]) (.put typed ""))}
                                typed))]
      (testing
        "REQ-PPG-021, REQ-CHA-005: two sites are tried one after the other, an Enter for each"
        (.put typed "too early")
        (let [sites {"a" (site "a" serve)
                     "b" (site "b" serve)}]
          (run! deref (mapv (fn [[n s]] (future (try! n s))) sites))
          (is (= #{"a" "b"} (set (map first @told))))
          (is (= [0 0] (map (fn [[la _]] (:exit @la)) (vals sites))))))
      (testing "REQ-PPG-021: one that ends before it is served asks for nothing"
        (reset! told [])
        (try! "c" (site "c" "echo http://a; exit 1"))
        (is (empty? @told)))
      (testing "REQ-PPG-021: without a keyboard, it fails instead of passing for tried"
        (let [[la log] (site "d" serve)]
          (sut/try-site! la
                         log
                         {:address "http://a"
                          :tell! (constantly nil)}
                         (sut/keyboard (java.io.BufferedReader. (java.io.StringReader. ""))))
          (is (= 1 (:exit @la)))))
      (fs/delete-tree dir))))
