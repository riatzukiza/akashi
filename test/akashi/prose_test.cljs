(ns akashi.prose-test
  (:require [akashi.renderer.prose :as prose]
            [cljs.test :refer [deftest is]]))

(defn- render [text]
  (prose/render text {:entry   {[:url "b.md"] {:id "b" :state :file :folder "w" :label "b.md"}
                                [:name "c"]   {:id "c" :state :missing :folder "w" :label "c.md"}
                                [:url "p.png"] {:id "p" :state :file}}
                      :go      identity
                      :html    (fn [text] [:html text])
                      :picture (fn [entry text] [:picture (:id entry) text])}))

(defn- bare
  "Without attributes, and with text that belongs together in one piece."
  [x]
  (if (vector? x)
    (let [[tag & more] x more (if (map? (first more)) (rest more) more)]
      (into [tag] (comp (remove nil?) (map bare) (partition-by string?)
                        (mapcat #(if (string? (first %)) [(apply str %)] %)))
            more))
    x))

(defn- shown [text] (subvec (bare (:content (render text))) 1))

(deftest markdown-becomes-elements
  (is (= [[:h1 " A " [:em "b"]] [:p "x " [:strong "y"] " " [:code "z*"] " & *"]]
         (shown "# A *b*\n\nx **y** `z*` &amp; \\*")))
  (is (= [[:ul [:li [:p "a"] [:ol [:li [:p "b"]]]] [:li [:p [:input] " c"]]]] (shown "- a\n  1. b\n- [x] c")))
  (is (= [[:blockquote [:p "q\n r"]]] (shown "> q\n> r")))
  (is (= [[:table [:thead [:tr [:th "a"] [:th "b"]]] [:tbody [:tr [:td "1"] [:td "2"]]]]] (shown "|a|b|\n|-|-|\n|1|2|")))
  (is (= [[:pre [:code [:span "x <b>"] "\n"]]] (shown "```\nx <b>\n```")))
  (is (= [[:p "a" [:br] "b"]] (shown "a<br>b")))
  (is (= [[:html "<div onclick=x>hi</div>"]] (shown "<div onclick=x>hi</div>")) "left to what makes it safe")
  (is (= [[:details.front [:summary "Settings of this file"] [:pre "a: 1"]] [:p "x"]] (shown "---\na: 1\n---\nx"))))

(deftest links-lead-where-they-are-known-to
  (is (= [[:p [:a "text"] " " [:a "c"] " " [:a "shown"] " " [:span "no"]]]
         (shown "[text](b.md) [[c]] [[c|shown]] [no](mailto:x@y.z)")))
  (is (= [[:p [:a "text"] " [none]"]] (shown "[text][r] [none]\n\n[r]: b.md")))
  (is (= [[:p [:picture "palt"] " " [:a [:picture "pin"]]]] (shown "![alt](p.png) [![in](p.png)](b.md)")))
  (is (= [[:p [:a "[1]"]]] (shown "[[1]](b.md)"))))

(deftest headings-can-be-gone-to
  (is (= [{:id "what-is-it" :level 1 :text "What is it?"} {:id "a_b--c" :level 2 :text "a_b & c"} {:id "what-is-it-1" :level 2 :text "What is it"}]
         (:headings (render "# What *is* it?\n## a_b & c\n## What is it")))))
