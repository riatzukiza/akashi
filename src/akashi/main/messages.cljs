(ns akashi.main.messages
  "What was read from Discord, in a database beside the log: every message with its text, and how
  far each channel has been read. The graph only gets what carries a link or a file, see
  discord.cljs, and never the text. Each page is saved together with how far it got, so that
  reading goes on where it was whenever Akashi stops."
  (:require ["fs" :as fs]
            ["node:sqlite" :refer [DatabaseSync]]
            ["path" :as path]
            [clojure.string :as str]
            [reagent.core :as r]))

(def ^:private tables
  "`newest` and `oldest` are the ends of what was read of a channel, without gaps between them.
  `last` is the newest message that Discord says there is, and `seen` what that was when all up
  to it was read: it may have been deleted since. `done` is set once the beginning was reached."
  "pragma journal_mode = wal;
   pragma synchronous = normal;
   create table if not exists guilds (id text primary key, name text not null);
   create table if not exists channels (
     id text primary key, guild text not null, parent text, category text, name text not null, type integer not null,
     position integer, last text, seen text, newest text, oldest text, done integer not null default 0,
     refused integer, refused_at integer, threads_done integer not null default 0, threads_at integer not null default 0,
     n integer not null default 0, github integer not null default 0, files integer not null default 0, links integer not null default 0);
   create table if not exists messages (
     n integer primary key, key text not null unique, channel text not null, guild text not null,
     author text not null, name text not null, bot integer not null, at integer not null, reply text,
     text text not null, names text not null, files_json text not null, links_json text not null,
     github integer not null, files integer not null, links integer not null, graphed integer not null default 0);
   create index if not exists by_channel on messages (channel, key);
   create index if not exists by_guild on messages (guild, key);
   create index if not exists with_github on messages (key) where github = 1;
   create index if not exists with_files on messages (key) where files = 1;
   create index if not exists with_links on messages (key) where links = 1;
   create index if not exists to_graph on messages (key) where graphed = 0 and (files = 1 or links = 1);
   create table if not exists refs (ref text primary key) without rowid;
   create virtual table if not exists words using fts5 (text, names, content = 'messages', content_rowid = 'n');
   create trigger if not exists words_added after insert on messages begin
     insert into words (rowid, text, names) values (new.n, new.text, new.names);
   end;
   create trigger if not exists words_changed after update of text, names on messages begin
     insert into words (words, rowid, text, names) values ('delete', old.n, old.text, old.names);
     insert into words (rowid, text, names) values (new.n, new.text, new.names);
   end;")

(defonce ^:private open (atom nil)) ; {:file :db :asked {sql statement}}
(defonce ^{:doc "Goes up when there is something new to show."} version (r/atom 0))
(defonce ^:private telling (atom nil))

(defn- changed!
  "Not more than once a second: pages come in quicker than anyone reads."
  []
  (when-not @telling
    (reset! telling (js/setTimeout (fn [] (reset! telling nil) (swap! version inc)) 1000))))

(defn close! []
  (some-> @telling js/clearTimeout)
  (reset! telling nil)
  (some-> ^js (:db @open) .close)
  (reset! open nil))

(defn open!
  "The same file again, as after a hot reload, changes nothing."
  [file]
  (when (not= file (:file @open))
    (close!)
    (fs/mkdirSync (path/dirname file) #js {:recursive true :mode 0700})
    ;; made by us first, as SQLite would let others read it
    (fs/closeSync (fs/openSync file "a" 0600))
    (let [^js db (DatabaseSync. file)]
      (.exec db tables)
      (reset! open {:file file :db db :asked {}}))))

(defn open? [] (some? @open))

(defn- statement ^js [sql]
  (or (get-in @open [:asked sql])
      (let [s (.prepare ^js (:db @open) sql)]
        (swap! open assoc-in [:asked sql] s)
        s)))

(defn- row->map [^js row]
  (into {} (map (fn [k] [(keyword k) (unchecked-get row k)])) (js-keys row)))

(defn- ask [sql & args]
  (when (open?)
    (let [^js s (statement sql)] (mapv row->map (array-seq (.apply (.-all s) s (into-array args)))))))

(defn- write! [sql & args]
  (let [^js s (statement sql)] (.apply (.-run s) s (into-array args))))

(defn- at-once
  "All that `f` writes, or nothing of it."
  [f]
  (let [^js db (:db @open)]
    (.exec db "begin")
    (try
      (let [found (f)] (.exec db "commit") found)
      (catch :default e (.exec db "rollback") (throw e)))))

;; --- ids ---------------------------------------------------------------------

(defn pad "An id of Discord as text that sorts by when it was made." [id] (when id (.padStart (str id) 20 "0")))
(defn bare [k] (str/replace k #"^0+" ""))
(defn made-at "When what has this id was made, in ms." [id] (+ 1420070400000 (js/Math.floor (/ (js/Number id) 4194304))))

;; --- servers and channels ----------------------------------------------------

(defn keep-guild! [{:keys [id name]}]
  (write! "insert into guilds values (?, ?) on conflict (id) do update set name = excluded.name" id name)
  (changed!))

(defn keep-channels!
  "What Discord lists of them. How far each was read stays."
  [all]
  (at-once
   (fn []
     (doseq [{:keys [id guild parent category name type position last]} all]
       (write! "insert into channels (id, guild, parent, category, name, type, position, last) values (?, ?, ?, ?, ?, ?, ?, ?)
              on conflict (id) do update set guild = excluded.guild, parent = excluded.parent, category = excluded.category,
                name = excluded.name, type = excluded.type, position = excluded.position,
                last = max(coalesce(excluded.last, ''), coalesce(last, ''))"
             id guild parent category name type (or position 0) (or (pad last) "")))))
  (changed!))

(defn guilds [] (ask "select * from guilds order by name, id"))
(defn channels [] (ask "select * from channels order by position, id"))
(defn channel [id] (first (ask "select * from channels where id = ?" id)))

(defn refuse! [id status]
  (write! "update channels set refused = ?, refused_at = ? where id = ?" status (js/Date.now) id)
  (changed!))

(defn threads-read! [id all?]
  (write! "update channels set threads_at = ?, threads_done = max(threads_done, ?) where id = ?" (js/Date.now) (if all? 1 0) id))

;; --- messages ----------------------------------------------------------------

(def ^:private flag #(if % 1 0))

(defn- keep! [channel guild {:keys [id author name bot? at reply text files links github?]}]
  (let [key   (pad id)
        new?  (empty? (ask "select 1 from messages where key = ?" key))
        links? (some (comp seq :ids) links)
        flags [(flag github?) (flag (seq files)) (flag links?)]]
    (apply write! "insert into messages (key, channel, guild, author, name, bot, at, reply, text, names, files_json, links_json, github, files, links)
                 values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                 on conflict (key) do update set name = excluded.name, text = excluded.text, names = excluded.names, files_json = excluded.files_json,
                   links_json = excluded.links_json, github = excluded.github, files = excluded.files, links = excluded.links, graphed = 0"
           key channel guild author name (flag bot?) at reply (or text "") (str/join " " (map :name files))
           (js/JSON.stringify (clj->js files)) (js/JSON.stringify (clj->js links)) flags)
    (doseq [ref (mapcat :ids links)] (write! "insert or ignore into refs values (?)" ref))
    (when new?
      (apply write! "update channels set n = n + 1, github = github + ?, files = files + ?, links = links + ? where id = ?" (conj flags channel)))))

(defn save!
  "A page of a channel, and how far that gets it. `done?` is given if the page tells whether
  there is anything before it, and `seen` once there is nothing after it."
  [{:keys [id guild]} found {:keys [done? seen]}]
  (at-once
   (fn []
     (doseq [m found] (keep! id guild m))
     (when-let [ks (seq (sort (map (comp pad :id) found)))]
       (write! "update channels set newest = max(coalesce(newest, ''), ?), oldest = min(coalesce(oldest, '~'), ?) where id = ?"
             (last ks) (first ks) id))
     (when (some? done?) (write! "update channels set done = ? where id = ?" (flag done?) id))
     (when seen (write! "update channels set seen = ? where id = ?" seen id))
     (write! "update channels set refused = null where id = ?" id)))
  (changed!))

(defn- parsed [s] (js->clj (js/JSON.parse s) :keywordize-keys true))

(defn- message [{:keys [key bot files_json links_json] :as row}]
  (-> (select-keys row [:key :channel :guild :author :name :at :reply :text])
      (assoc :id (bare key) :bot? (= 1 bot) :files (parsed files_json) :links (parsed links_json))))

(defn by-id [id] (some-> (first (ask "select * from messages where key = ?" (pad id))) message))

;; --- for the graph -----------------------------------------------------------

(defn to-graph
  "Of the messages that belong on the graph and aren't there yet, the last `n`."
  [n]
  (mapv message (ask "select * from messages where graphed = 0 and (files = 1 or links = 1) order by key desc limit ?" n)))

(defn graphed! [found]
  (at-once (fn [] (doseq [{:keys [key]} found] (write! "update messages set graphed = 1 where key = ?" key)))))

(defn ungraph! "For a log that knows nothing of them." [] (write! "update messages set graphed = 0 where graphed = 1"))

(defn refs "Ids on the graph of all that messages link to." [] (mapv :ref (ask "select ref from refs")))

;; --- to show -----------------------------------------------------------------

(defn- read-so-far
  "How much of the time since a channel was made has been read, from 0 to 1."
  [{:keys [id done newest oldest last]}]
  (cond (or (= 1 done) (= "" last)) 1
        (nil? newest)               0
        :else (let [now (made-at newest) from (min now (made-at id))]
                (if (= now from) 1 (max 0 (min 0.99 (/ (- now (made-at oldest)) (- now from))))))))

(defn overview
  "{:servers :totals}: every server with its channels, and how far all of it was read."
  []
  (let [all  (for [c (channels)] (assoc c :read (read-so-far c) :refused? (some? (:refused c))))
        open (remove :refused? all)
        sum  (fn [k] (reduce + (map k all)))]
    {:servers (vec (for [{:keys [id name]} (guilds)]
                     {:id id :name name
                      :channels (mapv #(select-keys % [:id :name :type :parent :category :n :github :files :links :read :refused?])
                                      (filter #(= id (:guild %)) all))}))
     :totals  {:messages (sum :n) :github (sum :github) :files (sum :files) :links (sum :links)
               :channels (count open) :done (count (filter #(= 1 (:read %)) open)) :refused (- (count all) (count open))
               :read     (if (seq open) (/ (reduce + (map :read open)) (count open)) 0)}}))

(defn- wanted-words
  "What someone typed as a query of FTS5, with every word as the beginning of one."
  [text]
  (->> (str/split (str text) #"\s+")
       (map #(str/replace % "\"" ""))
       (filter #(re-find #"(?u)[\p{L}\p{N}]" %))
       (map #(str "\"" % "\"*"))
       (str/join " ")
       not-empty))

(def ^:private most 500)

(defn found
  "{:all :more?}: the last messages, the newest first. Those of one `server` or `channel`, with its
  threads, `only` those with :github, :files or :links, with all the words in `text`, and
  when there is a message to go `around`, from a little after that one on."
  [{:keys [server channel only text around limit]}]
  (let [limit  (max 1 (min most (if (number? limit) limit 50)))
        words  (wanted-words text)
        family (when channel (mapv :id (ask "select id from channels where id = ?1 or parent = ?1" channel)))
        where  (cond-> []
                 channel (conj (into [(str "channel in (" (str/join ", " (repeat (count family) "?")) ")")] family))
                 (and server (not channel)) (conj ["guild = ?" server])
                 (#{:github :files :links} only) (conj [(str (name only) " = 1")])
                 words (conj ["n in (select rowid from words where words match ?)" words]))
        query  (fn [where order n]
                 (apply ask (str "select * from messages" (when (seq where) (str " where " (str/join " and " (map first where))))
                                 " order by key " order " limit ?")
                        (concat (mapcat rest where) [n])))
        from   (when around (:key (peek (query (conj where ["key >= ?" (pad around)]) "asc" 10))))
        rows   (query (cond-> where from (conj ["key <= ?" from])) "desc" (inc limit))]
    {:all   (mapv message (take limit rows))
     :later? (boolean (and from (seq (query (conj where ["key > ?" from]) "asc" 1))))
     :more? (< limit (count rows))}))
