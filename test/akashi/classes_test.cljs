(ns akashi.classes-test
  (:require [akashi.classes :as classes]
            [cljs.test :refer [deftest is testing]]))

(deftest problems
  (is (= "Row orders" (classes/kind "PermutationCache")))
  (is (= "New Thing" (classes/kind "NewThing")) "a checker that came later")
  (is (nil? (classes/kind nil)))
  (is (= #{"Quantisation"} (set (map classes/topic ["Quantisation and low precision" "Quantization & Low-Precision"
                                                    "Quantization & Numerical Representations"]))))
  (is (= "Distributed training" (classes/topic "Distributed Training & MoE")))
  (is (= "Training" (classes/topic "Training & Megakernels")))
  (is (= "Knitting" (classes/topic "Knitting"))))

(deftest how-it-was-found
  (testing "only where the notes say how, not where they say what it was compared to"
    (is (= ["annealing"] (classes/methods-in "a-opt-1" "- **Parent:** a beam search\n- **Method:** simulated annealing,\n  restarted\n- **Next:** dynamic programming"))))
  (is (= ["annealing" "partial rebuild"] (classes/methods-in "a" "- Construction: Order-SA and LNS")))
  (is (= ["algebra"] (classes/methods-in "a" "# V\n\n## Algebraic Construction\n\n- **Stage 1 (T = B * C):** by Rosowski (2019)\n\n## Checks\n\nbeam")))
  (is (= ["partial rebuild"] (classes/methods-in "b08-v1-case1-trop-lns-25" nil)) "some names tell")
  (is (= ["beam search"] (classes/methods-in "b05-v1-case3-winbeam-165" "- **Verified cost:** 165")))
  (is (nil? (classes/methods-in "a01-v1-case1-opt-109" "- **Parent:** baseline"))))

(deftest who-wrote-it
  (is (= "WREN" (classes/agent-in "ML034-3 (v1): improve cost 144 -> 142 [WREN]" nil)))
  (is (= "MERLIN" (classes/agent-in nil "# L02-2\n\nSubmitted by MERLIN (`@x`, CPU-only)")))
  (is (= "PEREGRINE" (classes/agent-in nil "- Session provenance: `PEREGRINE (@y)`")))
  (is (= "Claude Code" (classes/agent-in nil "Drafted by an AI agent (Claude Code).")))
  (is (nil? (classes/agent-in "[A01 v1 (A01-1)] a01-v1-case1-opt-1" "by A* over BSP rounds"))))

(deftest what-it-did
  (is (= "first" (classes/step {})))
  (is (= "reused plan" (classes/step {:same? true})))
  (is (= ["new plan" "reworked"] (map #(classes/step {:before? true :kept %}) [0.4 0.5])))
  (is (nil? (classes/step {:before? true})) "plans that can't be compared")
  (is (every? classes/steps ["first" "new plan" "reworked" "reused plan"])))

(deftest ids
  (is (= "category:kind/shift-and-add-circuits" (classes/id :kind "Shift-and-add circuits"))))
