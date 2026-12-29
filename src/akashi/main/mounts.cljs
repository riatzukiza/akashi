(ns akashi.main.mounts
  "Finds folders that containers mount but that are gone from this machine.

  Checking that the path exists is not enough. When Docker starts a container
  whose folder is gone it creates an empty one, owned by root, even where a file
  used to be. What gives those away is that they are newer than the container."
  (:require ["fs" :as fs]
            ["os" :as os]
            ["path" :as path]
            [clojure.string :as str]))

(defn- stat
  "nil when nothing is there. Throws when that cannot be told."
  [p]
  (try
    (let [s (fs/lstatSync p)]
      {:dir? (.isDirectory s) :uid (.-uid s) :born (.-birthtimeMs s)})
    (catch :default e
      (when-not (#{"ENOENT" "ENOTDIR"} (.-code e)) (throw e)))))

(defn- empty-dir? [p]
  (zero? (.-length (fs/readdirSync p))))

(def ^:private disk {:stat stat :empty? empty-dir?})

(def ^:private grace-ms
  "Docker creates a new container's folders moments after the container."
  60000)

(defn lost-root
  "nil if `source` is still there; otherwise the highest folder that vanished with
  it, so that everything lost in one go has the same root. `since` (ms) is when the
  folder is known to have been in place."
  ([source since] (lost-root disk source since))
  ([{:keys [stat empty?]} source since]
   (let [replaced? (fn [{:keys [dir? uid born]}]
                     (and dir? (= 0 uid) (> born (+ since grace-ms))))
         lost?     (fn [p] (let [s (stat p)] (or (nil? s) (replaced? s))))]
     (try
       (let [s (stat source)]
         (when (or (nil? s) (and (replaced? s) (empty? source)))
           (loop [p source]
             (let [parent (path/dirname p)]
               ;; "/" cannot be gone, though on a new machine it looks as new as one
               ;; that Docker made
               (if (and (not= parent (path/dirname parent)) (lost? parent)) (recur parent) p)))))
       ;; unreadable is not the same as gone
       (catch :default _ nil)))))

(defn- temporary? [p]
  (some #(str/starts-with? p (str % "/")) ["/tmp" "/var/tmp" (os/tmpdir)]))

(defn lost
  "[{:source :root}] for a container from `docker inspect`. Temporary folders are
  meant to disappear, so they do not count."
  [{:keys [Mounts Created State]}]
  (let [since (js/Date.parse (if (= "running" (:Status State)) (:StartedAt State) Created))]
    (for [source (sort (distinct (keep #(when (= "bind" (:Type %)) (:Source %)) Mounts)))
          :when  (not (temporary? source))
          :let   [root (lost-root source since)]
          :when  root]
      {:source source :root root})))

(defn missing-id [root] (str "missing:" root))

(defn label [root]
  (let [home (os/homedir)]
    (if (str/starts-with? root (str home "/")) (str "~" (subs root (count home))) root)))
