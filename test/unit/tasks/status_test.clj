(ns tasks.status-test
  (:require
   [babashka.fs      :as fs]
   [babashka.process :as p]
   [clojure.string   :as str]
   [clojure.test     :refer [deftest is testing]]
   [tasks.common     :refer [auto-build-dir]]))

(deftest unknown-project-test
  (testing "REQ-VUE-003: an unknown project is told, with the ones available"
    (let [root (str (fs/create-temp-dir))
          dir (str (fs/path root "lib_core"))]
      (fs/create-dirs dir)
      (p/shell {:dir dir} "git init -q")
      (let
        [{:keys [out]}
         (p/shell
          {:dir root
           :out :string
           :err :string
           :continue true}
          "bb"
          "-cp" (str (fs/absolutize "src") ":" (fs/path auto-build-dir "src"))
          "-e"
          "(require '[tasks.status :as t] '[auto-build.echo :refer [level1-header]]) (t/run level1-header [\"lib_cor\"])")]
        (is (str/includes? out "not a valid monorepo git repo"))
        (is (str/includes? out "lib_core")))
      (fs/delete-tree root))))
