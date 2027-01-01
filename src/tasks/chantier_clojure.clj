(ns tasks.chantier-clojure
  "The `clojure` command an editor starts its REPL by, in a clone of a chantier: the other clones are taken instead of the versions
  pinned, as the tasks of the projects do. CIDER gives its own libraries by `-Sdeps`: they are kept."
  (:require
   [auto-build.project.chantier :as build-chantier]
   [babashka.process            :as p]
   [clojure.edn                 :as edn]))

(defn- deep-merge [a b] (if (and (map? a) (map? b)) (merge-with deep-merge a b) b))

(defn command
  "The command `clojure` with `args` to run in `dir`. One that starts no program, such as `-Spath` alone, is left as it is."
  [dir args]
  (let [[before after] (split-with #(not (re-find #"^-[MXA](:|$)" %)) args)
        [options [_ given & others]] (split-with #(not= "-Sdeps" %) before)
        [_ option local & more] (when (seq after)
                                  (build-chantier/clojure-cmd dir (into ["clojure"] after)))]
    (if (= "-Sdeps" option)
      (vec (concat ["clojure"]
                   options
                   others
                   ["-Sdeps"
                    (pr-str (deep-merge (if given (edn/read-string given) {})
                                        (edn/read-string local)))]
                   more))
      (into ["clojure"] args))))

(defn -main [& args] (apply p/exec (command "." args)))
