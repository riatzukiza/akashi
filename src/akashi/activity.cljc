(ns akashi.activity
  "What you do, as it happens: keys, what i3 and Emacs did, and what changed on the graph
  after it. Each source only says what it saw. What caused what is worked out from that
  here and never stored, so better rules also apply to what was recorded before. Pure.

  An entry is {:n number :at ms :source :keys | :i3 | :emacs | :graph :what text}, and
    :keys   :key and :mods, :text if it types something, :window that had the focus
    :i3     \"shortcut\" with :key :mods :command, or what happened to a :window or :desktop
    :emacs  \"command\" with :command :keys :buffer :mode :ms, :typed n for that many letters
            in a row, :saves the file it saved, :to the buffer it went to
    :graph  what happened to a resource, with :id :kind :label"
  (:require [clojure.string :as str]))

;; --- the keyboard ------------------------------------------------------------

(defn keymap
  "{code [name shifted]} from `xmodmap -pke`."
  [text]
  (into {} (keep (fn [line]
                   (when-let [[_ code names] (re-matches #"keycode\s+(\d+) =\s*(.*)" line)]
                     (let [[plain shifted] (remove str/blank? (str/split names #"\s+"))]
                       (when plain [(parse-long code) [plain (or shifted plain)]])))))
        (str/split-lines text)))

(def ^:private modifiers
  {"Control_L" "Ctrl" "Control_R" "Ctrl" "Shift_L" "Shift" "Shift_R" "Shift"
   "Alt_L" "Alt" "Alt_R" "Alt" "Meta_L" "Alt" "Meta_R" "Alt"
   "Super_L" "Super" "Super_R" "Super" "ISO_Level3_Shift" "AltGr"})

(def ^:private order ["Super" "Ctrl" "Alt" "AltGr" "Shift"])
(defn- in-order [mods] (filterv (set mods) order))

(def ^:private signs
  "What X calls the keys that type something other than a letter or digit."
  {"space" " " "exclam" "!" "quotedbl" "\"" "numbersign" "#" "dollar" "$" "percent" "%" "ampersand" "&"
   "apostrophe" "'" "parenleft" "(" "parenright" ")" "asterisk" "*" "plus" "+" "comma" "," "minus" "-"
   "period" "." "slash" "/" "colon" ":" "semicolon" ";" "less" "<" "equal" "=" "greater" ">"
   "question" "?" "at" "@" "bracketleft" "[" "backslash" "\\" "bracketright" "]" "asciicircum" "^"
   "underscore" "_" "grave" "`" "braceleft" "{" "bar" "|" "braceright" "}" "asciitilde" "~"})

(defn- sign [name] (or (signs name) (when (= 1 (count name)) name)))

(defn read-keys
  "Goes on from `state`, {:down #{code} :press? bool}, with a line of `xinput test-xi2`.
  Gives [state key]: a key when one went down that wasn't held already, {:key :mods :text}."
  [{:keys [down press? release?] :as state} names line]
  (let [code (some-> (re-matches #"\s+detail: (\d+)\s*" line) second parse-long)]
    (cond
      (str/starts-with? line "EVENT") [{:down     (or down #{})
                                        :press?   (str/includes? line "(RawKeyPress)")
                                        :release? (str/includes? line "(RawKeyRelease)")} nil]
      (nil? code)                     [state nil]
      release?                        [{:down (disj down code)} nil]
      (or (not press?) (down code))   [{:down (or down #{})} nil]
      :else
      (let [[plain shifted] (names code [(str "key " code)])
            mods  (in-order (keep (comp modifiers first names) down))
            text  (sign (if (some #{"Shift"} mods) shifted plain))
            types (and text (not-any? #{"Super" "Ctrl" "Alt"} mods))]
        [{:down (conj down code)}
         (when-not (modifiers plain)
           (cond-> {:key plain :mods mods}
             text  (assoc :sign text)
             types (assoc :text text)))]))))

(defn chord
  "\"Ctrl+Shift+F5\". A shifted letter is itself."
  [{:keys [key mods text]}]
  (cond
    (= " " text) "Space"
    text         text
    :else        (str/join "+" (conj (vec mods) (if (= "space" key) "Space" (if (= 1 (count key)) (str/upper-case key) key))))))

(def ^:private emacs-names
  {"space" "SPC" "Return" "RET" "KP_Enter" "RET" "Escape" "ESC" "Tab" "TAB" "ISO_Left_Tab" "TAB" "BackSpace" "DEL"})

(defn- as-emacs
  "What Emacs calls a key."
  [{:keys [key mods sign]}]
  (let [has    (set mods)
        ;; with Ctrl there are no capitals: C-S-a
        letter (when (and (has "Ctrl") (has "Shift") sign (re-matches #"[A-Za-z]" sign)) (str/lower-case sign))
        base   (or (emacs-names key) letter sign (str "<" (str/lower-case key) ">"))]
    (str (when (has "Ctrl") "C-") (when (has "Alt") "M-")
         (when (and (has "Shift") (or (emacs-names key) letter (nil? sign))) "S-")
         (when (has "Super") "s-") base)))

(defn- emacs-keys
  "Those in the text that Emacs describes a sequence with."
  [text]
  (->> (str/split (or text "") #"\s+")
       (remove str/blank?)
       (map #(reduce (fn [s [from to]] (str/replace s from to)) %
                     [["<return>" "RET"] ["<escape>" "ESC"] ["<tab>" "TAB"] ["<backspace>" "DEL"] ["<backtab>" "S-TAB"]]))))

;; --- i3 ----------------------------------------------------------------------

(def ^:private i3-mods {"Mod4" "Super" "Mod1" "Alt" "ctrl" "Ctrl" "Control" "Ctrl" "shift" "Shift" "Shift" "Shift" "Mod5" "AltGr"})

(defn of-i3
  "An event of `i3-msg -t subscribe`, or nil for one that says nothing about what you do.
  Leaves out titles. `->id` names an X window."
  [{:keys [change binding container current]} ->id]
  (cond
    binding
    (when (= "run" change)
      (let [command (:command binding)]
        {:what "shortcut" :key (:symbol binding) :mods (in-order (keep i3-mods (:event_state_mask binding)))
         :command (subs command 0 (min 200 (count command)))}))

    (:window container)
    (when (#{"new" "close" "focus" "move" "floating"} change)
      (cond-> {:what change :window (->id (:window container))}
        (get-in container [:window_properties :class]) (assoc :class (get-in container [:window_properties :class]))))

    current
    (when (= "focus" change) {:what "workspace" :desktop (:name current)})))

;; --- what caused what --------------------------------------------------------

(def ^:private near-ms "The same key press, reported by two programs." 300)

(defn- same-chord? [a b]
  (and (= (str/lower-case (or (:key a) "")) (str/lower-case (or (:key b) ""))) (= (set (:mods a)) (set (:mods b)))))

(defn- distance [at entry] (abs (- at (:at entry))))

(defn- latest
  "The one of `entries`, newest first, that fits and is closest to `entry`, at most `ms`
  before it. `early` allows for one that was reported a bit too late."
  [entries {:keys [at]} ms early fits?]
  (->> entries
       (drop-while #(< (+ at early) (:at %)))
       (take-while #(<= (- at ms) (:at %)))
       (filter fits?)
       (sort-by #(distance at %))
       first))

(defn- expects?
  "Whether an i3 command would do this."
  [command {:keys [what]}]
  (case what
    "workspace" (re-find #"\bworkspace\b" command)
    "focus"     (re-find #"\b(focus|workspace|kill|move|scratchpad)\b" command)
    "move"      (re-find #"\bmove\b" command)
    "floating"  (re-find #"\bfloating\b" command)
    "close"     (re-find #"\bkill\b" command)
    "new"       (re-find #"\bexec\b" command)
    nil))

(defn- typed-in
  "The key presses for `wanted`, newest last, if those were the last ones in that window."
  [before {:keys [at window]} wanted]
  (let [pressed      (->> before
                          (drop-while #(< (+ at 60) (:at %)))
                          (filter #(and (= :keys (:source %))
                                        (or (nil? window) (nil? (:window %)) (= window (:window %))))))
        ;; one just after it may be the last key, told late, or already the next thing you type
        [late early] (split-with #(< at (:at %)) pressed)
        match        (fn [pressed]
                       (loop [[k & more] pressed, [w & left] (reverse wanted), until at, found ()]
                         (cond
                           (nil? w) found
                           ;; thinking halfway through a sequence is fine, for a while
                           (or (nil? k) (< 10000 (- until (:at k))) (not= w (as-emacs k))) nil
                           :else (recur more left (:at k) (cons k found)))))]
    (->> (cons early (map #(drop % pressed) (range (count late))))
         (filter seq)
         (sort-by #(distance at (first %)))
         (some match))))

(defn- of-git? [{:keys [command]}] (boolean (re-find #"^(magit|with-editor|git-commit|vc-)" (or command ""))))

(defn- causes-of
  "[{:from n :why text :sure? bool}] for an entry, given those `before` it, newest first."
  [before {:keys [source what] :as entry}]
  (let [link (fn [why sure? e] (when e [{:from (:n e) :why why :sure? sure?}]))]
    (case source
      :i3
      (if (= "shortcut" what)
        (link "the same keys" true
              (latest before entry near-ms near-ms #(and (= :keys (:source %)) (same-chord? % entry))))
        (link "what i3 was told to do" (not= "new" what)
              (latest before entry (if (= "new" what) 8000 400) 50
                      #(and (= :i3 (:source %)) (= "shortcut" (:what %)) (expects? (:command %) entry)))))

      :emacs
      (when-let [wanted (seq (emacs-keys (:keys entry)))]
        (mapv (fn [k] {:from (:n k) :why "the same keys" :sure? true}) (typed-in before entry wanted)))

      :graph
      (or (link "the same file" true
                (latest before entry 5000 0 #(and (:saves %) (= (:saves %) (:id entry)))))
          (when (#{:repo :branch :commit} (:kind entry))
            (link "a Git command just before" false
                  (latest before entry 8000 0 #(and (= :emacs (:source %)) (of-git? %))))))
      nil)))

(defn causes
  "{n [{:from n :why :sure?}]} for `entries`, in the order they came in."
  [entries]
  (let [sorted (vec (sort-by (juxt :at :n) entries))
        total  (count sorted)]
    (into {}
          (keep-indexed
           (fn [i {:keys [n at source] :as entry}]
             (when-not (= :keys source)
               ;; two programs that report the same thing do so in any order
               (let [end  (loop [j (inc i)] (if (and (< j total) (<= (:at (sorted j)) (+ at near-ms))) (recur (inc j)) j))
                     near (->> (rseq (subvec sorted 0 end))
                               (take-while #(<= (- at 30000) (:at %)))
                               (remove #(= n (:n %))))]
                 (when-let [from (seq (causes-of near entry))] [n (vec from)])))))
          sorted)))

(defn chains
  "What led to what, newest first: [{:n :at :steps [[entry ...] ...]}]. A step has all that
  the one before it led to; the keys of one sequence are one step. Leaves out what led to
  nothing."
  [entries causes]
  (let [by      (into {} (map (juxt :n identity)) entries)
        effects (reduce-kv (fn [m n from] (reduce (fn [m {f :from}] (update m f (fnil conj []) n)) m from)) {} causes)
        ;; one sequence of keys starts at its last key
        lead    (fn [n] (:from (peek (causes n))))
        roots   (distinct (for [n (keys causes) :let [from (lead n)] :when (not (causes from))] from))]
    (->> roots
         (keep (fn [root]
                 (when (by root)
                   (let [steps (loop [now [root] seen #{root} steps []]
                                 (let [next (into [] (comp (mapcat effects) (distinct) (remove seen)) now)]
                                   (if (seq next)
                                     (recur next (into seen next) (conj steps (vec (sort-by :at (keep by next)))))
                                     steps)))
                         keys  (vec (keep (comp by :from) (causes (:n (ffirst steps)))))]
                     {:n root :at (:at (by root)) :steps (into [keys] steps)}))))
         (sort-by :at >)
         vec)))

(defn short-mode [text] (str/replace text #"(-major)?-mode$" ""))

;; --- where commands come from ------------------------------------------------

(defn origin
  "{:layer :package} of the file a command was defined in, either may be missing."
  [{:keys [layers packages]} file]
  (when file
    (let [name  (or (second (re-find #"/(?:elpa|quelpa)/(?:.*/)?([^/]+?)-\d[\d.]*(?:snapshot)?/[^/]+$" file))
                    (second (re-find #"([^/]+?)\.el(?:c|\.gz)?$" file)))
          of    (->> layers
                     (filter #(str/starts-with? file (:dir %)))
                     (sort-by (comp count :dir) >)
                     first)
          known (get packages name)]
      (cond
        of    {:layer (:name of)}
        known {:layer (first (:layers known)) :package name}
        (re-find #"/(?:elpa|quelpa)/" file) {:package name}
        :else {}))))

;; --- what you use ------------------------------------------------------------

(def no-use {:commands {} :shortcuts {} :since nil :until nil :last nil})

(defn count-in
  "Adds an entry to what was used so far."
  [use {:keys [at source what command keys typed mods key file] :as entry}]
  (let [use (if (= :emacs source) (-> use (update :since #(or % at)) (assoc :until at)) use)]
    (cond
      (and (= :emacs source) (= "origin" what)) (assoc-in use [:files command] file)

      (and (= :emacs source) command (not typed))
      (-> use
          (update-in [:commands command :n] (fnil inc 0))
          (assoc-in [:commands command :last] at)
          (cond-> keys (update-in [:commands command :keys keys] (fnil inc 0))))

      (and (= :i3 source) (= "shortcut" what))
      ;; i3 tells of a shortcut once it is done, so after where it went, if anywhere
      (let [k    (chord {:key key :mods mods})
            went (:went use)]
        (cond-> (-> use
                    (update-in [:shortcuts k] (fn [s] (-> s (update :n (fnil inc 0)) (assoc :command command :last at))))
                    (assoc :last {:chord k :at at :command command})
                    (dissoc :went))
          (and went (<= 0 (- at (:at went)) 50) (expects? command went))
          (update-in [:shortcuts k :to (:desktop went)] (fnil inc 0))))

      ;; the only thing after a shortcut that is worth remembering is where it goes
      (and (= :i3 source) (= "workspace" what))
      (if (and (:last use) (<= 0 (- at (:at (:last use))) 50) (expects? (:command (:last use)) entry))
        (update-in use [:shortcuts (:chord (:last use)) :to (:desktop entry)] (fnil inc 0))
        (assoc use :went (select-keys entry [:at :what :desktop])))

      :else use)))

(defn- used-in [use setup]
  (for [[command c] (:commands use)]
    (merge (dissoc c :keys) {:name command :keys (mapv first (sort-by (comp - val) (:keys c)))}
           (origin setup (get-in use [:files command])))))

(defn report
  "What is used of each layer: {:since :until :total :layers [{:name :state :asked? :own?
  :packages [{:name :loaded?}] :commands [{:name :n :keys}]}] :other commands}. A layer is
  \"used\" if one of its commands ran, \"loaded\" if only something of it was loaded, which may
  well do its work without any command, and otherwise \"asleep\"."
  [use {:keys [layers packages] :as setup}]
  (let [commands (used-in use setup)
        by       (group-by :layer commands)
        line     (fn [cs] (mapv #(select-keys % [:name :n :keys :package]) (sort-by (juxt (comp - :n) :name) cs)))
        inside   (reduce-kv (fn [m name {:keys [layers loaded]}]
                              (reduce #(update %1 %2 (fnil conj []) {:name name :loaded? (boolean loaded)}) m layers))
                            {} packages)]
    {:since  (:since use)
     :until  (:until use)
     :total  (reduce + (map :n commands))
     :layers (vec (for [{:keys [name asked own]} layers
                        :let [ps (vec (sort-by :name (inside name))) cs (by name)]]
                    {:name     name
                     :asked?   (boolean asked)
                     :own?     (boolean own)
                     :state    (cond (seq cs) "used" (some :loaded? ps) "loaded" :else "asleep")
                     :n        (reduce + (map :n cs))
                     :packages ps
                     :commands (line cs)}))
     :other  (line (by nil))}))

;; --- for the graph -----------------------------------------------------------

(def ^:private often "Seen this many times it is taken to be so." 3)

(defn command-id [name] (str "command:" name))
(defn layer-id [name] (str "layer:" name))

(defn resources
  "[id kind label attrs edges] of the layers and packages of Spacemacs, and the commands and
  shortcuts you use, linked by what was seen often enough. Without counts: those would
  change all the time."
  [use {:keys [layers packages] :as setup}]
  (let [commands (filter #(<= often (:n %)) (used-in use setup))
        used     (into #{} (keep :layer) commands)]
    (concat
     (for [{:keys [name]} layers]
       [(layer-id name) :layer name {:layer/used? (when (used name) true)} []])
     (for [[name {:keys [layers loaded]}] packages]
       [(str "elisp:" name) :elisp name {:elisp/loaded? (when loaded true)}
        (mapv #(vector "part of" (layer-id %)) layers)])
     (for [{:keys [name layer package]} commands]
       [(command-id name) :command name {}
        (cond (and package (get packages package)) [["comes from" (str "elisp:" package)]]
              layer                                [["comes from" (layer-id layer)]]
              :else                                [])])
     (for [{:keys [name]} commands
           [keys n] (get-in use [:commands name :keys]) :when (<= often n)]
       [(str "shortcut:emacs:" name ":" keys) :shortcut keys {:shortcut/in "Emacs"} [["runs" (command-id name)]]])
     (for [[chord {:keys [n command to]}] (:shortcuts use) :when (<= often n)]
       [(str "shortcut:i3:" chord) :shortcut chord {:shortcut/in "i3" :shortcut/does command}
        (vec (for [[desktop n] to :when (<= often n)] ["goes to" (str "desktop:" desktop)]))]))))

(defn touches
  "Ids on the graph that an entry is about."
  [{:keys [source id window desktop buffer to command saves]}]
  (into #{} (remove nil?)
        [id (when (not= :keys source) window) buffer to saves
         (when desktop (str "desktop:" desktop))
         (when (and (= :emacs source) command) (command-id command))]))
