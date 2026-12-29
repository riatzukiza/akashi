// The only bridge between a page and the main process. Payloads are EDN strings.
const { contextBridge, ipcRenderer } = require("electron");

// Not named "akashi": that global is the root of our ClojureScript namespaces.
contextBridge.exposeInMainWorld("akashiBridge", {
  watch: (edn) => ipcRenderer.invoke("akashi:watch", edn),
  unwatch: (edn) => ipcRenderer.invoke("akashi:unwatch", edn),
  dispatch: (edn) => ipcRenderer.invoke("akashi:dispatch", edn),
  onPatches: (f) => void ipcRenderer.on("akashi:patches", (_, edn) => f(edn)),
});
