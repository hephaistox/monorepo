(ns tasks.trials
  "The trials by hand that follow a delivery of several projects, `bb chantier la` or `bb propagate`: one queue, the static
  sites, served on the computer, then the applications, as soon as `la` runs the commit delivered. Each is opened in the
  browser, and the next one waits for an answer: `ok` says the trial is good, anything else leaves the site to try. Nothing
  is kept: run again, the command asks for what is on `la` and not in production yet.

  Without a terminal nobody can answer: nothing is started nor opened, all are left to try. That is no failure, the
  commits are on `la`."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [auto-build.tasks.ship       :as ship]
   [babashka.fs                 :as fs]
   [babashka.http-client        :as http]
   [babashka.process            :as p]
   [cheshire.core               :as json]
   [clojure.edn                 :as edn]
   [clojure.string              :as str]
   [tasks.la                    :as la]))

(def poll-ms "Between two looks at a site that starts." 1000)

(def start-ms "How long a static site has to answer, once started." (* 2 60 1000))

(def la-ms "How long the applications are waited for, as `bb la` does." (* 20 60 1000))

(defn terminal?
  "Is there someone to answer: are the input and the output a terminal?"
  []
  (every? #(zero? (:exit (p/shell {:continue true} "test" "-t" %))) ["0" "1"]))

(defn open!
  "Opens `address` in the browser. When it can't, the address told is enough."
  [address]
  (try (p/shell {:continue true
                 :out :string
                 :err :string}
                (if (fs/which "open") "open" "xdg-open")
                address)
       (catch java.io.IOException _ nil)))

(defn answer!
  "The line typed, what was typed before being forgotten: it answered nothing. `nil` once the keyboard is closed."
  []
  (while (.ready ^java.io.Reader *in*) (.read ^java.io.Reader *in*))
  (read-line))

(defn- try!
  "Opens the site and waits for the answer: is the trial good?"
  [{:keys [normalln]} {:keys [name address]}]
  (normalln name "- on" (str address ": try it, then type ok, or anything else to leave it to try"))
  (flush)
  (open! address)
  (= "ok"
     (some-> (answer!)
             str/trim
             str/lower-case)))

(defn- response
  "What `url` answers, `{:status :body}`, `nil` when nothing does."
  [url]
  (try (http/get url
                 {:throw false
                  :timeout 20000})
       (catch Exception _ nil)))

;; ********************************************************************************
;; A static site
;; ********************************************************************************

(defn- copy!
  "A copy, in `w`, of what `target` holds on GitHub for the project in `dir`, with its npm packages: the clone may be elsewhere."
  [dir target w]
  (let [{:keys [ok? err]}
        (ship/sh dir "git" "worktree" "add" "-q" "--detach" w (str "origin/" target))]
    (when-not ok? (throw (ex-info (str "it can't be copied: " err) {})))
    (when (and (fs/exists? (fs/path w "package-lock.json"))
               (not (:ok? (ship/sh w "npm" "ci" "--no-audit" "--no-fund"))))
      (throw (ex-info "its npm packages can't be installed" {})))))

(defn- stop!
  "Ends the site served by `running`: it waits for Enter, and is stopped if that is not enough."
  [running]
  (try (doto (:in running) (.write (.getBytes "\n")) (.flush) (.close))
       ;; ended meanwhile
       (catch java.io.IOException _ nil))
  (when-not (deref running 10000 nil) (p/destroy-tree running)))

(defn- try-site!
  "Serves the static site by its own `bb local`, from a copy of what was delivered, and has it tried. Returns the item, `:ok?`
  or with the `:reason` it could not be."
  [printers
   {:keys [dir target address log]
    :as item}]
  (let [item (dissoc item :reason)
        tmp (str (fs/create-temp-dir {:prefix "trial"}))
        w (str (fs/path tmp (fs/file-name dir)))
        remove-copy! (fn []
                       (ship/sh dir "git" "worktree" "remove" "--force" w)
                       (fs/delete-tree tmp {:force true}))
        on-stop (Thread. ^Runnable remove-copy!)]
    (.addShutdownHook (Runtime/getRuntime) on-stop)
    (try (when (response address)
           (throw (ex-info (str "something else is served on " address ", stop it first") {})))
         (copy! dir target w)
         (fs/create-dirs (fs/parent log))
         (let [running (p/process {:dir w
                                   :extra-env build-chantier/outside
                                   :out (fs/file log)
                                   :err :out
                                   :shutdown p/destroy-tree}
                                  "bb"
                                  "local")]
           (try (loop [n (quot start-ms poll-ms)]
                  (cond
                    (not (p/alive? running)) (throw (ex-info (str "it does not start: "
                                                                  (la/last-said (slurp log))
                                                                  ", see " log)
                                                             {}))
                    (response address) nil
                    (zero? n) (throw (ex-info (str "it does not answer, see " log) {}))
                    :else (do (Thread/sleep poll-ms) (recur (dec n)))))
                (assoc item :ok? (try! printers item))
                (finally (stop! running))))
         (catch clojure.lang.ExceptionInfo e (assoc item :reason (ex-message e)))
         (finally (.removeShutdownHook (Runtime/getRuntime) on-stop) (remove-copy!)))))

;; ********************************************************************************
;; An application
;; ********************************************************************************

(defn la-settings
  "How the trial environment of the application in `dir` is asked what it runs, `{:url :version :health}`: the `:la` of the
  path its `bb.edn` declares."
  [dir]
  (->> (edn/read-string {:default (fn [_ v] v)} (slurp (str (fs/path dir "bb.edn"))))
       (tree-seq coll? seq)
       (some #(when (map? %) (let [la (:la %)] (when (and (map? la) (:version la)) la))))))

(defn- la-address
  "The address of `la` of the application in `dir`: in its `bb.edn`, else in the variable `LA_URL` of its repository."
  [dir {:keys [url]}]
  (some-> (or url (not-empty (:out (ship/sh dir "gh" "variable" "get" "LA_URL"))))
          (str/replace #"/+$" "")))

(defn- runs?
  "Does `la` of the application run the commit delivered, in good health?"
  [{:keys [address sha]
    {[path k] :version
     :keys [health]}
    :la}]
  (let [commit (try (get (json/parse-string (:body (response (str address path))) true) k)
                    ;; off, it answers a page
                    (catch Exception _ nil))]
    (and (string? commit)
         (<= 7 (count commit))
         (str/starts-with? sha commit)
         (= 200 (:status (response (str address health)))))))

(defn- try-applications!
  "Has the applications tried, each once its `la` runs the commit delivered, the first ready first. Returns the items."
  [{:keys [normalln]
    :as printers}
   items]
  (when (seq items)
    (normalln "Waiting for la to run the commits delivered:" (str/join ", " (map :name items))))
  (loop [done []
         left items
         n (quot la-ms poll-ms)]
    (let [ready (first (filter runs? left))]
      (cond
        (empty? left) done
        ready (recur (conj done (assoc ready :ok? (try! printers ready))) (remove #{ready} left) n)
        (pos? n) (do (Thread/sleep poll-ms) (recur done left (dec n)))
        :else (into done
                    (map #(assoc % :reason "la does not run the commit delivered, in good health"))
                    left)))))

;; ********************************************************************************
;; The queue
;; ********************************************************************************

(defn to-try
  "What there is to try of the project `name`, whose clone is in `dir`: its item, or `nil` when it has no trial environment, its
  `target` being `main`, or when production has all of it. `site?` for a static site, served on `address`; `log` is the
  file for what it prints, and `reason` why its delivery could not start it."
  [dir {:keys [name target site? address log reason]}]
  (when (= "la" target)
    (ship/sh dir "git" "fetch" "-q" "origin")
    (let [sha-of #(:out (ship/sh dir "git" "rev-parse" "--verify" "-q" (str "origin/" %)))
          sha (sha-of target)]
      (when-not (= sha (sha-of "main"))
        (let [la (when-not site? (la-settings dir))]
          {:name name
           :dir dir
           :target target
           :site? (boolean site?)
           :sha sha
           :la la
           :address (if site? address (la-address dir la))
           :log log
           :reason reason})))))

(defn try-all!
  "Has the `items` tried one by one, see [[to-try]], and tells those tried, then those left to try with their address. Returns
  them, `:ok?` being those tried."
  [{:keys [title normalln]
    :as printers}
   items]
  (let [{sites true
         applications false}
        (group-by :site? items)
        ends (cond
               (empty? items) []
               (terminal?) (do (title "To try, one at a time")
                               (into (mapv #(try-site! printers %) sites)
                                     (try-applications! printers applications)))
               :else (concat sites applications))
        {tried true
         left false}
        (group-by (comp boolean :ok?) ends)]
    (when (seq tried) (normalln "Delivered and tried:" (str/join ", " (map :name tried))))
    (when (seq left)
      (normalln "Delivered, still to try, by the same command in a terminal:")
      (doseq [{:keys [name address site? reason]} left]
        (normalln (str "  "
                       name
                       " - "
                       (or address "its address can't be read")
                       (when site? ", once `bb local` runs in its directory")
                       (when reason (str " - " reason))))))
    ends))
