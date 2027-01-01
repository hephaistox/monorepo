(ns tasks.trials-test
  "The queue of the trials by hand. No browser is opened, and nobody is asked: both are replaced."
  (:require
   [babashka.fs          :as fs]
   [babashka.http-client :as http]
   [babashka.process     :as p]
   [clojure.string       :as str]
   [clojure.test         :refer [deftest is testing]]
   [tasks.trials         :as sut]))

(defn- free-port [] (with-open [s (java.net.ServerSocket. 0)] (.getLocalPort s)))

(defn- git
  [dir & args]
  (str/trim (:out (apply p/shell
                         {:dir (str dir)
                          :out :string
                          :err :string}
                         "git"
                         args))))

(defn- served
  "The `bb.edn` of a project whose task `local` answers `body` on `port`, until Enter."
  [port body]
  (pr-str {:tasks {:requires '([org.httpkit.server :as server])
                   'local (list 'do
                                (list 'server/run-server
                                      (list 'fn
                                            ['_]
                                            {:status 200
                                             :body body})
                                      {:port port
                                       :ip "127.0.0.1"})
                                '(System/exit (if (read-line) 0 1)))}}))

(defn- project!
  "A clone in `root` of a project whose `la` holds `bb-edn`, that `main` has not."
  [root n bb-edn]
  (let [dir (fs/path root n)
        remote (fs/path root "remotes" n)]
    (run! fs/create-dirs [dir remote])
    (git remote "init" "-q" "--bare" "-b" "main")
    (git dir "init" "-q" "-b" "main")
    (git dir "config" "user.name" "t")
    (git dir "config" "user.email" "t@example.invalid")
    (git dir "remote" "add" "origin" (str remote))
    (git dir "commit" "-q" "--allow-empty" "-m" "init")
    (git dir "push" "-q" "origin" "main" "main:la")
    (spit (str (fs/path dir "bb.edn")) bb-edn)
    (git dir "add" "-A")
    (git dir "commit" "-q" "-m" "work")
    (git dir "push" "-q" "origin" "main:la")
    (str dir)))

(defn- try-all!
  "What [[sut/try-all!]] says of `items`, `answers` being typed in turn: `{:ends :opened :said}`, `:opened` with what each address
  answered then."
  [terminal? answers items]
  (let [opened (atom [])
        answers (atom answers)
        said (atom [])
        say! (fn [& texts] (swap! said conj (str/join " " texts)) nil)]
    (with-redefs [sut/terminal? (constantly terminal?)
                  sut/poll-ms 50
                  sut/la-ms 200
                  sut/open! (fn [address] (swap! opened conj [address (slurp address)]))
                  sut/answer! #(let [a (first @answers)]
                                 (swap! answers rest)
                                 a)]
      (let [ends (sut/try-all! {:title say!
                                :normalln say!}
                               items)]
        {:ends (into {}
                     (map (juxt
                           :name
                           #(into {} (filter (comp some? val)) (select-keys % [:ok? :reason]))))
                     ends)
         :opened @opened
         :said (str/join "\n" @said)}))))

(deftest sites-test
  (let [root (fs/create-temp-dir)
        [a b] (repeatedly #(free-port))
        address #(str "http://127.0.0.1:" %)
        item (fn [n port]
               (sut/to-try (project! root n (served port n))
                           {:name n
                            :target "la"
                            :site? true
                            :address (address port)
                            :log (str (fs/path root (str n ".log")))}))
        items [(item "a" a) (item "b" b)]]
    (testing "REQ-CHA-023: the sites are opened one after the other, ok says that the trial is good"
      (let [{:keys [ends opened said]} (try-all! true [" OK " ""] items)]
        (is (= [[(address a) "a"] [(address b) "b"]] opened))
        (is (= {"a" {:ok? true}
                "b" {:ok? false}}
               ends))
        (is (str/includes? said "Delivered and tried: a"))
        (is (str/includes? said (str "b - " (address b)))
            "REQ-CHA-024: left to try, with its address")))
    (testing "REQ-CHA-023: nothing is left of a trial, neither a server nor a copy"
      (is (thrown? java.io.IOException (slurp (address a))))
      (is (= 1 (count (str/split-lines (git (fs/path root "a") "worktree" "list"))))))
    (testing "REQ-CHA-024: without a terminal, nothing is opened, all are to try"
      (let [{:keys [ends opened]} (try-all! false [] items)]
        (is (empty? opened))
        (is (= #{"a" "b"} (set (keys ends))))
        (is (not-any? :ok? (vals ends)))))
    (testing
      "REQ-CHA-024: a site that does not start is to try, with the reason, and the next one goes on"
      (let [broken (sut/to-try
                    (project! root
                              "c"
                              (pr-str {:tasks {'local '(do (println "no page") (System/exit 1))}}))
                    {:name "c"
                     :target "la"
                     :site? true
                     :address (address (free-port))
                     :log (str (fs/path root "c.log"))})
            {:keys [ends opened said]} (try-all! true ["ok"] [broken (second items)])]
        (is (str/includes? (get-in ends ["c" :reason]) "no page"))
        (is (str/includes? said "it does not start"))
        (is (= 1 (count opened)))
        (is (get-in ends ["b" :ok?]))))
    (testing "REQ-CHA-024: once in production, nothing is to try"
      (git (fs/path root "a") "push" "-q" "origin" "main")
      (is (nil? (sut/to-try (str (fs/path root "a"))
                            {:name "a"
                             :target "la"
                             :site? true}))))
    (fs/delete-tree root)))

(deftest applications-test
  (let [root (fs/create-temp-dir)
        app (fn [n url]
              (sut/to-try (project! root
                                    n
                                    (pr-str {:tasks {:init (list 'def
                                                                 'path
                                                                 {:kind :application
                                                                  :la {:url (str url "/")
                                                                       :version ["/version" :commit]
                                                                       :health "/health"}})}}))
                          {:name n
                           :target "la"}))
        sha (atom {})
        items [(app "late" "http://late") (app "ready" "http://ready") (app "off" "http://off")]
        asked (atom 0)]
    (doseq [{:keys [name]
             s :sha}
            items]
      (swap! sha assoc name s))
    (is (= "http://late" (:address (first items))))
    (testing
      "REQ-CHA-023: the applications are tried once la runs the commit delivered, the first ready first; REQ-CHA-024: one that does not is to try"
      (with-redefs [http/get (fn [url _]
                               (let [[_ n path] (re-find #"http://(\w+)(/.*)" url)]
                                 (when (= "off" n) (throw (java.io.IOException. "off")))
                                 {:status 200
                                  :body (if (= "/health" path)
                                          ""
                                          (format "{\"commit\":\"%s\"}"
                                                  (if (and (= "late" n) (< (swap! asked inc) 3))
                                                    "0000000"
                                                    (subs (@sha n) 0 7))))}))
                    slurp (let [s slurp]
                            (fn [x & more]
                              (if (str/starts-with? (str x) "http") "" (apply s x more))))]
        (let [{:keys [ends opened said]} (try-all! true ["ok" "no"] items)]
          (is (= ["http://ready" "http://late"] (map first opened)))
          (is (= {:ok? true} (ends "ready")))
          (is (= {:ok? false} (ends "late")))
          (is (str/includes? (get-in ends ["off" :reason]) "la does not run"))
          (is (str/includes? said "Delivered and tried: ready")))))
    (fs/delete-tree root)))
