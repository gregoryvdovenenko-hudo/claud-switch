const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('api', {
  onState: cb => ipcRenderer.on('state', (_, s) => cb(s)),
  select: id => ipcRenderer.send('select', id),
  add: () => ipcRenderer.send('add'),
  rename: (id, n) => ipcRenderer.send('rename', id, n),
  timer: (id, until) => ipcRenderer.send('timer', id, until),
  remove: id => ipcRenderer.send('remove', id),
  launch: (id, pick) => ipcRenderer.invoke('launch', id, pick),
  nav: c => ipcRenderer.send('nav', c),
  onNav: cb => ipcRenderer.on('nav', (_, s) => cb(s)),
  refresh: () => ipcRenderer.send('refresh'),
  settings: s => ipcRenderer.send('settings', s),
  handoff: id => ipcRenderer.invoke('handoff', id)
});
