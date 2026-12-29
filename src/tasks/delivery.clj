(ns tasks.delivery
  "The page « Du commit local à la production » (`docs/codox/livraison.md`) rules how every project is delivered. The page
  beside it links each of its rules to the requirements holding it: this checks that link, in both ways."
  (:require
   [auto-build.tasks.socle :as build-socle]
   [babashka.fs            :as fs]
   [clojure.set            :as set]
   [clojure.string         :as str]
   [tasks.common           :refer [auto-build-dir]]))

(def page "The page that rules." "docs/codox/livraison.md")

(def trace
  "The page linking the rules of [[page]] to their requirements."
  "docs/codox/livraison-exigences.md")

(defn sections
  "The titles of the sections of the markdown `text`."
  [text]
  (map second (re-seq #"(?m)^## (.+?)\s*$" text)))

(defn rows
  "The rules of the table of the markdown `text`, `{:section :rule :requirements}`, a requirement being
  `[project id]`, `project` nil for one of the monorepo."
  [text]
  (for [line (str/split-lines text)
        :when (str/starts-with? line "|")
        :let [[_ section rule requirements] (map str/trim (str/split line #"\|"))]
        :when (not (or (#{"Section" "Requirement"} section)
                       (re-matches #"-+" section)
                       ;; one of the details
                       (str/starts-with? section "`")))]
    {:section section
     :rule rule
     :requirements (mapv (comp vec rest)
                         (re-seq #"`(?:([a-z-]+):)?(REQ-[A-Z]+-\d+)`" (str requirements)))}))

(defn details
  "The requirements the markdown `text` declares as details the page does not tell, `{[project id] reason}`."
  [text]
  (into {}
        (for [[_ project id reason]
              (re-seq #"(?m)^\| *`(?:([a-z-]+):)?(REQ-[A-Z]+-\d+)` *\|([^|\n]*)\|" text)]
          [[project id] (str/trim reason)])))

(def delivery-families
  "The requirements about delivery, by project: each is linked to a rule of the [[page]], or declared as one of the
  [[details]]."
  {nil #{"PPG" "CHA" "LVR"}
   "auto-build" #{"SHP" "PUB"}})

(defn- untold
  "What is wrong with the requirements on delivery of `defined`, those `linked` to a rule and the `declared` details."
  [defined linked declared]
  (let [shown (fn [[project id]] (str (when project (str project ":")) id))]
    (concat (for [[project families] delivery-families
                  id (sort (get defined project))
                  :when (and (families (second (re-find #"^REQ-([A-Z]+)-" id)))
                             (not (contains? linked [project id]))
                             (not (contains? declared [project id])))]
              (str "requirement on delivery, neither in a rule nor in the details: "
                   (shown [project id])))
            (for [[requirement reason] (sort-by (comp shown key) declared)
                  :when (str/blank? reason)]
              (str "detail without reason: " (shown requirement))))))

(defn findings
  "What is wrong between the text of the [[page]] and the one of the [[trace]], as texts; `defined` gives the ids of the
  requirements by project, a project whose requirements could not be read being `nil`."
  [page-text trace-text defined]
  (let [titles (set (sections page-text))
        rules (rows trace-text)
        traced (set (map :section rules))
        linked (set (mapcat :requirements rules))
        declared (details trace-text)]
    (concat (for [t (sort (set/difference titles traced))] (str "section without requirement: " t))
            (for [t (sort (set/difference traced titles))] (str "section not in the page: " t))
            (for [{:keys [rule requirements]} rules
                  :when (empty? requirements)]
              (str "rule without requirement: " rule))
            (for [[project id] (sort-by str (into linked (keys declared)))
                  :let [ids (get defined project #{})]
                  :when (and ids (not (contains? ids id)))]
              (str "requirement that does not exist: " (when project (str project ":")) id))
            (untold defined linked declared))))

(defn local-definitions
  "The ids of the requirements of the monorepo in `root`, and of the auto-build it pins."
  [root]
  {nil (build-socle/socle-definitions (fs/path root "specs"))
   "auto-build" (build-socle/socle-definitions (fs/path auto-build-dir "specs"))})

(defn check
  "Checks the [[trace]] of the monorepo in `root`, against the main of the socle too. Returns an exit code."
  [{:keys [title normalln errorln uri-str]
    :as printers}
   root]
  (title "Requirements of the page on delivery")
  (let [tmp (fs/create-temp-dir)
        text #(slurp (str (fs/path root %)))]
    (try (let [socle (build-socle/clone! build-socle/socle-url tmp root)
               _ (when-not socle
                   (build-socle/warn printers
                                     "Can't read the socle - its requirements are not checked"))
               wrong (findings (text page)
                               (text trace)
                               (assoc (local-definitions root)
                                      "socle"
                                      (some-> (:dir socle)
                                              build-socle/socle-definitions)))]
           (doseq [w wrong] (errorln (uri-str trace) "-" w))
           (if (seq wrong)
             1
             (do (normalln (count (rows (text trace))) "rules, each held by a requirement") 0)))
         (finally (fs/delete-tree tmp)))))
