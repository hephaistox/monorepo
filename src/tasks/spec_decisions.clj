(ns tasks.spec-decisions
  "The decisions the specs of a project take by themselves: its requirements, what its PRD settles, the parts of its
  architecture, the entities, rules and reactions of its domain. Each is found in the text of its file, where the
  opinion on it is kept too, as a comment above it:

  `// avis : accord 2026-12-26 0123456789ab — comment`

  The hexadecimal is the fingerprint of the decision judged, opinions left out. The elements, what is a choice and the
  opinions are read by auto-build, whose `bb tidy` checks them in each project: both give the same fingerprints."
  (:require
   [auto-build.tasks.spec-choices :as spec-choices]
   [clojure.string                :as str]))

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
    (mapv (fn [{:keys [id start kind name title n fingerprint]
                block :text}]
            (merge {:id id
                    :f file
                    :spec ext
                    :k kind
                    :nom name
                    :n n
                    :titre title
                    :ligne (inc (count (filter #{\newline} (subs text 0 start))))
                    :texte block
                    :choix (spec-choices/choice? kind block)
                    :h fingerprint
                    :avis (:avis (spec-choices/opinion-above text start))
                    :start start}
                   (fields ext block)))
          (spec-choices/decisions file text))))
