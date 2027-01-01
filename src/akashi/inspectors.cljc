(ns akashi.inspectors
  "The inspectors, and which views send what you click to which of them. Any view can
  send to several, and an inspector can take from several. Views and inspectors go by the
  name of their panel. Pure."
  (:require [akashi.graphs :as graphs]
            [malli.core :as m]))

(def Inspector
  [:map {:closed true}
   [:id pos-int?]
   [:from [:or [:= :any] [:set :keyword]]]]) ; :any is all views, also those yet to come

(def valid?
  (m/validator [:and [:vector Inspector]
                [:fn (fn [all] (or (empty? all) (apply distinct? (map :id all))))]]))

(def initial [{:id 1 :from :any}])

(defn panel
  "What its window is called."
  [id]
  (if (= 1 id) :inspector (keyword (str "inspector-" id))))

(defn panel->id [k]
  (if (= :inspector k)
    1
    (some-> (re-matches #"inspector-(\d+)" (name k)) second parse-long)))

(defn title [id] (str "Inspector " id))

(defn sources
  "[panel name] of every view that things can be clicked in."
  [graphs]
  (into (mapv (juxt (comp graphs/panel :id) :name) graphs)
        [[:sidebar "Overview"] [:desktop "Workspaces"] [:emacs "Emacs"] [:documents "Documents"] [:discord "Discord"]
         [:activity "Activity"] [:race "Race to Zero"] [:layout "Layout"]]))

(defn takes?
  "Whether an inspector shows what is clicked in `source`; nil is nowhere in particular."
  [{:keys [from]} source]
  (or (nil? source) (= :any from) (contains? from source)))

(defn add
  "One more, that takes from `source` only."
  [all source]
  (conj (vec all) {:id (inc (reduce max 0 (map :id all))) :from #{source}}))

(defn tie
  "Has the inspector `id` take from `source`, or no longer. `known` are the panels of all sources."
  [all id source on? known]
  (mapv (fn [{:keys [from] :as inspector}]
          (if (= id (:id inspector))
            (assoc inspector :from ((if on? conj disj) (if (= :any from) (set known) from) source))
            inspector))
        all))

(defn- change-ties [all f]
  (mapv (fn [{:keys [from] :as inspector}]
          (cond-> inspector (set? from) (update :from f)))
        all))

(defn tie-like
  "For a graph made from another: it sends to the same ones."
  [all source like]
  (change-ties all #(cond-> % (% like) (conj source))))

(defn untie
  "For a graph that was closed: the next one may get its name."
  [all source]
  (change-ties all #(disj % source)))

(defn receivers
  "Ids of the inspectors that show what is clicked in `source`. What is clicked in an
  inspector itself only that one shows, even if it is `held`, a set of ids."
  [all held source]
  (if-let [id (some-> source panel->id)]
    (filterv #(= id %) (map :id all))
    (into [] (comp (filter #(takes? % source)) (map :id) (remove (or held #{}))) all)))
