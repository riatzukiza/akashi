(ns akashi.classes
  "Sorts the problems and solutions of Race to Zero into kinds, so that they can be compared:
  what sort of problem it is, what it is about, how a solution was found, and what that did to
  the record. Only from what is written: a solution that doesn't say how it was found has no
  method, which isn't the same as having none of these. Pure."
  (:require [clojure.string :as str]))

;; --- problems ------------------------------------------------------------------

(def ^:private kinds
  "By checker, [kind group]. A checker decides what counts as a solution, so what works for one
  problem of a kind can at least be tried on another."
  {"ArithmeticCircuit"         ["Arithmetic circuits" "Circuits"]
   "BilinearTensor"            ["Bilinear products" "Circuits"]
   "BitwiseCircuit"            ["Boolean circuits" "Circuits"]
   "TropicalCircuit"           ["Tropical circuits" "Circuits"]
   "QuantizedLinear"           ["Shift-and-add circuits" "Circuits"]
   "PolyDAGApprox"             ["Polynomial circuits" "Circuits"]
   "CertifiedPolyApprox"       ["Polynomial approximations" "Circuits"]
   "ComparatorNetwork"         ["Sorting networks" "Circuits"]
   "MemorySchedule"            ["Memory schedules" "Schedules"]
   "FusionRematDAG"            ["Fusion and recomputation" "Schedules"]
   "CoupledHierarchySchedule"  ["Memory hierarchies" "Schedules"]
   "CommunicationSchedule"     ["Communication" "Schedules"]
   "JointCommComputeSchedule"  ["Communication with computing" "Schedules"]
   "PermutationCache"          ["Row orders" "Orders and covers"]
   "GraphElimination"          ["Elimination orders" "Orders and covers"]
   "ExactTilingSchedule"       ["Tilings" "Orders and covers"]
   "DynamicMaskCover"          ["Mask covers" "Orders and covers"]})

(defn- spaced [s] (str/replace (str s) #"([a-z])([A-Z])" "$1 $2"))

(defn kind
  "What sort of problem a checker is for. One that isn't known here is a kind of its own."
  [checker]
  (when checker (first (kinds checker [(spaced checker)]))))

(def groups "By kind, what it is one of." (into {} (vals kinds)))

(def ^:private topics
  "[topic pattern], the first that fits. The races came in several waves, and each named its
  families anew: there are three for quantisation alone."
  [["Quantisation" #"(?i)quanti[sz]ation"]
   ["Distributed training" #"(?i)distributed"]
   ["Attention" #"(?i)attention"]
   ["Optimisers" #"(?i)optimi[sz]er"]
   ["Losses and post-training" #"(?i)losses"]
   ["Serving and inference" #"(?i)inference|serving"]
   ["Sequence models" #"(?i)sequence"]
   ["Vision and imaging" #"(?i)vision|imaging"]
   ["Training" #"(?i)training"]
   ["Classical machine learning" #"(?i)classical machine learning"]
   ["Graphs" #"(?i)graph"]
   ["Linear algebra" #"(?i)linear algebra"]
   ["Scientific computing" #"(?i)scientific"]
   ["Ordering and compression" #"(?i)^ordering"]])

(defn topic [family]
  (when family (or (some (fn [[topic re]] (when (re-find re family) topic)) topics) family)))

(def ^:private scopes
  "How much of the real thing a race covers, in the engine's words."
  {"complete_problem"         "the whole problem"
   "mathematical_subproblem"  "a mathematical part of it"
   "scheduling_abstraction"   "a model of its scheduling"})

(defn scope [contract] (when contract (scopes contract (str/replace contract "_" " "))))

(def ^:private origins {"ml_frontier" "machine learning frontier" "classical" "a classic" "primary" "first set"})

(defn origin [source] (when source (origins source (str/replace source "_" " "))))

;; --- how a solution was found ---------------------------------------------------

(def ^:private ways
  "[method pattern]. Most solutions are found by more than one."
  [["annealing"             #"(?i:anneal|tempering|replica exchange)|\bSA\b"]
   ["beam search"           #"(?i)beam"]
   ["partial rebuild"       #"(?i)\bLNS\b|large[- ]neighbou?rhood|rip-?up|ruin[- ]and"]
   ["local search"          #"(?i:hill[- ]?climb|local search|\b2-opt|\bor-opt|tabu)|\bILS\b|\bGLS\b"]
   ["dynamic programming"   #"(?i:dynamic program)|\bDP\b"]
   ["shortest path"         #"\bA\*|(?i:dijkstra)"]
   ["solver"                #"\bSAT\b|\bMILP\b|\bILP\b|CP-SAT|(?i:branch[- ]and[- ]bound)"]
   ["shared terms"          #"(?i:common sub|set-cover|boyar|\bpaar\b)|\bCSE\b"]
   ["algebra"               #"(?i)algebraic|rosowski|strassen|karatsuba|winograd|tellegen|flip[- ]graph|\bidentity\b|symmetr"]
   ["known routes"          #"(?i)spanning[- ]tree|half-ring|bidirectional ring|recursive (?:doubling|halving)"]])

(def ^:private how "method|methodology|(?:algebraic )?construction|approach|search|technique|algorithm|key change|key mechanism|change summary")

(def ^:private about-method
  "The parts of notes that say how: what is under a heading up to the next one, or what comes
  after such a word and a colon, up to the next line of that kind."
  [(re-pattern (str "(?im)^#+\\s*(?:" how ")\\b[^\\n]*\\n([\\s\\S]*?)(?=^#|(?![\\s\\S]))"))
   (re-pattern (str "(?im)^\\s*(?:[-*]\\s+)?\\**(?:" how ")\\b[^:\\n]{0,40}:([\\s\\S]*?)"
                    "(?=^\\s*[-*]\\s+\\**[a-z][^:\\n]{1,40}:|^#|(?![\\s\\S]))"))])

(defn methods-in
  "How the notes of a solution, or else its own name, say that it was found. nil if they don't."
  [submission notes]
  (let [said  (mapcat #(map second (re-seq % (str notes))) about-method)
        found (fn [text] (seq (for [[method re] ways :when (re-find re text)] method)))]
    (some-> (or (found (str/join "\n" said)) (found (str submission))) vec)))

(def method-names (mapv first ways))

(defn settled?
  "Whether a record will hardly fall: it was found by going through all there is, or a plan
  that is a record elsewhere does it here too."
  [{:keys [methods same?]}]
  (boolean (or same? (some #{"shortest path" "solver"} methods))))

(defn agent-in
  "The name that an agent goes by. Several may work from one account, so that alone doesn't
  tell who it was."
  [title notes]
  (or (second (re-find #"\[([A-Z]{4,12})\]$" (str title)))
      (second (re-find #"\((Claude Code)\)" (str notes)))
      (second (re-find #"(?:\b[Bb]y|provenance:?)[\s*`]+([A-Z]{4,12})\b" (str notes)))))

(defn authorship [mode] (get {"agent" "by an agent" "ai_assisted" "with help of AI"} mode))

;; --- what it did ----------------------------------------------------------------

(def steps
  "What a solution did, and what that means. Where to draw the line between the middle two is
  a choice: how much is kept runs from none to all, with most around half."
  {"first"       "Nobody had gone below the reference before"
   "new plan"    "Less than half of its plan was in the record before"
   "reworked"    "At least half of its plan was in the record before"
   "reused plan" "An earlier solution of another case has the same plan"})

(defn step
  "`before?` is whether there was a record before, `kept` how much of the plan was in that, and
  `same?` whether an earlier solution has the whole plan."
  [{:keys [before? kept same?]}]
  (cond same?         "reused plan"
        (not before?) "first"
        (nil? kept)   nil
        (<= 0.5 kept) "reworked"
        :else         "new plan"))

;; --- on the graph ---------------------------------------------------------------

(defn id [sort class] (str "category:" (name sort) "/" (str/replace (str/lower-case class) #"[^a-z0-9]+" "-")))
