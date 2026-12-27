(ns tasks.spec-decisions
  "The decisions the specs of a project take by themselves: its requirements, what its PRD settles, the parts of its
  architecture, the entities, rules and reactions of its domain. Each is found in the text of its file, where the
  opinion on it is kept too, as a comment above it:

  `// avis : accord 2026-12-26 0123456789ab — comment`

  The hexadecimal is the fingerprint of the decision judged, opinions left out. The elements, what is a choice and the
  opinions are read by auto-build, whose `bb tidy` checks them in each project: both give the same fingerprints."
  (:require
   [auto-build.tasks.socle-registry :as registry]
   [auto-build.tasks.spec-choices   :as spec-choices]
   [clojure.string                  :as str]))

(def kinds
  "By extension of the files, the elements that are decisions."
  {"sysreq" #{"requirement"}
   "prd" #{"goal" "feature" "constraint" "open-question" "assumption" "hypothesis" "risk"}
   "arch" #{"externalSystem" "container" "component" "environment"}
   "domain" #{"entity" "aggregate" "invariant" "reaction"}})

(defn- one-line
  [s]
  (some-> s
          (str/replace #"\s+" " ")
          str/trim))

(def ^:private labels
  "What a field of an element is called on the page, in the order to show them, the first one found being its statement."
  [["statement" nil]
   ["summary" nil]
   ["question" nil]
   ["intervention" nil]
   ["resolution" "Réponse"]
   ["context" "Contexte"]
   ["value-proposition" "Pourquoi"]
   ["expected-outcome" "Effet attendu"]
   ["mechanism" "Pourquoi"]
   ["validation-method" "Vérification"]
   ["impact-if-wrong" "Si c'est faux"]
   ["validation-plan" "Vérification"]
   ["rationale" "Pourquoi"]
   ["mitigation-plan" "Parade"]
   ["technology" "Technologie"]])

(defn- fields
  "What the `block` of an element says: `:enonce`, and `:champs`, `[label text]` each."
  [ext block]
  (if (= "sysreq" ext)
    (let [string #(one-line (second (re-find % block)))]
      {:enonce (string #"(?m)^ *\"([^\"]*)\"")
       :champs (remove (comp nil? second)
                       [["Pourquoi" (string #"(?m)^    :: \"([^\"]*)\"")]
                        ["Source" (string #"(?m)^    source \"([^\"]*)\"")]])})
    (let [value (fn [k]
                  (one-line (second (re-find (re-pattern (str "(?m)^ +" k " \"([^\"]*)\""))
                                             block))))
          found (for [[k label] labels :let [v (value k)] :when v] [label v])
          described (one-line (second (re-find #"^[^{\"]*:: \"([^\"]*)\"" block)))
          statement (or described (some (fn [[label v]] (when-not label v)) found))
          items (fn [k]
                  (some->> (re-find (re-pattern (str "(?s)" k " \\{(.*?)\\n +\\}")) block)
                           second
                           (re-seq #"\"([^\"]*)\"")
                           (map (comp one-line second))
                           seq
                           (str/join " ; ")))
          bare (fn [k] (second (re-find (re-pattern (str "(?m)^ +" k " ([a-z-]+)\\s*$")) block)))]
      {:enonce statement
       :champs (remove (comp nil? second)
                       (concat (filter first found)
                               [["Exclu" (items "non-goals")]
                                ["Porte"
                                 (some-> (re-find #"satisfies \[([^\]]*)\]" block)
                                         second
                                         one-line)]
                                ["État" (bare "status")]]))})))

(defn read-file
  "The decisions of the spec `file`, whose text is `text`, in order. `:n` tells apart those of the same kind and name."
  [file text]
  (let [ext (last (str/split file #"\."))]
    (first
     (reduce (fn [[found seen]
                  {:keys [start kind nom titre]
                   :as heading}]
               (let [block (spec-choices/element-text ext text heading)
                     n (get seen [kind nom] 0)]
                 [(conj found
                        (merge {:id (registry/fingerprint (pr-str [file kind nom n]))
                                :f file
                                :spec ext
                                :k kind
                                :nom nom
                                :n n
                                :titre titre
                                :ligne (inc (count (filter #{\newline} (subs text 0 start))))
                                :texte block
                                :choix (spec-choices/choice? kind block)
                                :h (registry/fingerprint block)
                                :avis (:avis (spec-choices/opinion-above text start))
                                :start start}
                               (fields ext block)))
                  (update seen [kind nom] (fnil inc 0))]))
             [[] {}]
             (spec-choices/headings ext text)))))

(defn write-opinions
  "The `text` of the spec `file` with the opinions `by-id`, and what became of each: `:written`, `:same`, or `:changed`
  when the decision is no longer the one judged, then left alone."
  [file text by-id]
  (let [found (into {} (map (juxt :id identity)) (read-file file text))]
    ;; From the last one of the file to the first: those still to write stay where they were read
    (reduce (fn [[text outcomes] [id {:keys [verdict le lu commentaire]}]]
              (let [{:keys [start h]} (get found id)]
                (if (not= lu h)
                  [text (assoc outcomes id :changed)]
                  (let [{:keys [from to]} (spec-choices/opinion-above text start)
                        line-start (inc (or (str/last-index-of text "\n" (dec start)) -1))
                        written (str (subs text 0 (or from line-start))
                                     (subs text line-start start)
                                     "// avis : "
                                     (name verdict)
                                     " "
                                     le
                                     " "
                                     lu
                                     (when-not (str/blank? commentaire)
                                       (str " — " (one-line commentaire)))
                                     "\n"
                                     (subs text (or to line-start)))]
                    [written (assoc outcomes id (if (= written text) :same :written))]))))
            [text {}]
            (sort-by (fn [[id]] (- (get-in found [id :start] 0))) by-id))))
