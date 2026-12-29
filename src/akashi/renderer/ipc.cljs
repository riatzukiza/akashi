(ns akashi.renderer.ipc
  "EDN over the preload bridge, as re-frame effects."
  (:require [cljs.reader :as reader]
            [re-frame.core :as rf]))

(defn- bridge ^js [] (.-akashiBridge js/window))

(defn listen! []
  (.onEvents (bridge) #(rf/dispatch [:events/received (reader/read-string %)]))
  (.onStatus (bridge) #(rf/dispatch [:status/received (reader/read-string %)])))

(defn- call [promise on-result]
  (-> promise
      (.then #(rf/dispatch (conj on-result (reader/read-string %))))
      (.catch #(rf/dispatch (conj on-result {:error (ex-message %)})))))

(rf/reg-fx :ipc/load (fn [on-result] (call (.load (bridge)) on-result)))

(rf/reg-fx :ipc/command
           (fn [{:keys [command on-result]}]
             (call (.command (bridge) (pr-str command)) on-result)))

(rf/reg-fx :ipc/inspect
           (fn [{:keys [id on-result]}]
             (call (.inspect (bridge) (pr-str id)) on-result)))
