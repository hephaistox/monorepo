(ns tasks.spec-decisions
  "The decisions the specs of a project take by themselves: its requirements, what its PRD settles, the parts of its
  architecture, the entities, rules and reactions of its domain. Each is found in the text of its file, where the
  opinion on it is kept too, as a comment above it:

  `// avis : accord 2026-12-26 0123456789ab — comment`

  The hexadecimal is the fingerprint of the decision judged, opinions left out."
  (:require
   [auto-build.tasks.socle-registry :as registry]
   [clojure.string                  :as str]))

(def kinds
  "By extension of the files, the elements that are decisions."
  {"sysreq" #{"requirement"}
   "prd" #{"goal" "feature" "constraint" "open-question" "assumption" "hypothesis" "risk"}
   "arch" #{"externalSystem" "container" "component" "environment"}
   "domain" #{"entity" "aggregate" "invariant" "reaction"}})

(def ^:private containers
  "The elements judged by their heading only: what they hold is judged by itself."
  #{"container"})

(def ^:private opinion-re
  #"(?m)^[ \t]*// avis : (accord|refus) (\d{4}-\d{2}-\d{2}) ([0-9a-f]{12})(?: — (.*))?\n")

(defn- one-line
  [s]
  (some-> s
          (str/replace #"\s+" " ")
          str/trim))

(defn- element-end
  "The offset in `text` where the element starting at `start` ends: after its closing brace, or at a blank line or the
  brace of its parent when it has none of its own. With `heading?`, before its opening brace."
  [text start heading?]
  (let [n (count text)]
    (loop [i start
           depth 0]
      (if (>= i n)
        n
        (let [c (.charAt ^String text i)]
          (cond
            (= \" c) (recur (loop [j (inc i)]
                              (cond
                                (>= j n) n
                                (= \\ (.charAt ^String text j)) (recur (+ 2 j))
                                (= \" (.charAt ^String text j)) (inc j)
                                :else (recur (inc j))))
                            depth)
            (str/starts-with? (subs text i (min n (+ 2 i))) "//")
            (recur (let [eol (str/index-of text "\n" i)] (or eol n)) depth)
            (= \{ c) (if (and heading? (zero? depth)) i (recur (inc i) (inc depth)))
            (= \} c) (cond
                       (zero? depth) i
                       (= 1 depth) (inc i)
                       :else (recur (inc i) (dec depth)))
            (and (zero? depth) (re-find #"^\n[ \t]*\n" (subs text i (min n (+ 200 i))))) i
            :else (recur (inc i) depth)))))))

(defn- headings
  "Where the elements of a text of extension `ext` start: `{:start :kind :nom :titre}` each, in order."
  [ext text]
  (let [matches (fn [re f]
                  (let [m (re-matcher re text)]
                    (loop [found []]
                      (if (.find m)
                        (recur (conj found (assoc (f #(.group m (int %))) :start (.start m 1))))
                        found))))]
    (case ext
      "sysreq" (matches #"(?m)^ +((REQ-[A-Z]+-\d+) \"([^\"]*)\")"
                        (fn [g]
                          {:kind "requirement"
                           :nom (g 2)
                           :titre (g 3)}))
      "prd"
      (matches
       #"(?m)^ +((goal|feature|constraint|open-question|assumption|hypothesis|risk) (?:(FEAT-\d+) )?\"([^\"]*)\" \{)"
       (fn [g]
         {:kind (g 2)
          :nom (or (g 3) (g 4))
          :titre (one-line (g 4))}))
      "arch" (matches #"(?m)^ +((externalSystem|container|component|environment) (\w+))"
                      (fn [g]
                        {:kind (g 2)
                         :nom (g 3)
                         :titre (g 3)}))
      "domain" (sort-by :start
                        (concat (matches #"(?m)^ +((entity|aggregate|invariant|reaction) (\w+))"
                                         (fn [g]
                                           {:kind (g 2)
                                            :nom (g 3)
                                            :titre (g 3)}))
                                ;; a rule named in the `invariants` of an element
                                (matches #"(?m)^ +((\w+) :: \"[^\"]*\" \{)"
                                         (fn [g]
                                           {:kind "invariant"
                                            :nom (g 2)
                                            :titre (g 2)}))))
      [])))

(defn- element-text
  [ext text {:keys [start kind nom]}]
  (-> (if (= "sysreq" ext)
          ;; the text the registry of a project would read
          (get-in (registry/requirements (str "  " (subs text start))) [nom :text])
          (subs text start (element-end text start (contains? containers kind))))
      (str/replace opinion-re "")
      str/trimr))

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

(defn choice?
  "Does the spec tell this element as a choice made, rather than describe the project? The constraints and the questions
  of a PRD are; a requirement is when it names who decided it, or when."
  [kind block]
  (or
   (contains? #{"constraint" "open-question"} kind)
   (and
    (= "requirement" kind)
    (some?
     (re-find
      #"[Dd]écisions? (?:d'\p{Lu}|de l'(?:éditeur|exploitant)|du mainteneur)|[Dd]écidée? (?:le \d|par )"
      (one-line block))))))

(defn- opinion-above
  "The opinion written just above the offset `start` of `text`, with where its comment starts and ends."
  [text start]
  (let [line-start (inc (or (str/last-index-of text "\n" (dec start)) -1))
        before (when (pos? line-start)
                 (inc (or (str/last-index-of text "\n" (- line-start 2)) -1)))]
    (when before
      (when-let [[_ verdict le lu comment] (re-matches opinion-re (subs text before line-start))]
        {:from before
         :to line-start
         :avis (cond-> {:verdict verdict
                        :le le
                        :lu lu}
                 comment (assoc :commentaire comment))}))))

(defn read-file
  "The decisions of the spec `file`, whose text is `text`, in order. `:n` tells apart those of the same kind and name."
  [file text]
  (let [ext (last (str/split file #"\."))]
    (first
     (reduce (fn [[found seen]
                  {:keys [start kind nom titre]
                   :as heading}]
               (let [block (element-text ext text heading)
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
                                :choix (choice? kind block)
                                :h (registry/fingerprint block)
                                :avis (:avis (opinion-above text start))
                                :start start}
                               (fields ext block)))
                  (update seen [kind nom] (fnil inc 0))]))
             [[] {}]
             (headings ext text)))))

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
                  (let [{:keys [from to]} (opinion-above text start)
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
