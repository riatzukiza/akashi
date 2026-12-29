// The only bridge between the page and the main process. Payloads are EDN strings.
const { contextBridge, ipcRenderer } = require("electron");

// Not named "akashi": that global is the root of our ClojureScript namespaces.
contextBridge.exposeInMainWorld("akashiBridge", {
  load: () => ipcRenderer.invoke("akashi:load", "nil"),
  command: (edn) => ipcRenderer.invoke("akashi:command", edn),
  inspect: (edn) => ipcRenderer.invoke("akashi:inspect", edn),
  onEvents: (f) => void ipcRenderer.on("akashi:events", (_, edn) => f(edn)),
  onStatus: (f) => void ipcRenderer.on("akashi:status", (_, edn) => f(edn)),
});
