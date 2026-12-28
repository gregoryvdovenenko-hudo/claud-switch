(async () => {
  const sleep = ms => new Promise(r => setTimeout(r, ms));
  try {
    let el = null;
    for (let i = 0; i < 40 && !el; i++) {
      el = document.querySelector('div[contenteditable="true"]');
      if (!el) await sleep(500);
    }
    if (!el) { CSBridge.onHandoff('nofield'); return; }
    el.focus();
    document.execCommand('insertText', false, __TEXT__);
    await sleep(1500);
    let sent = false;
    for (let i = 0; i < 20 && !sent; i++) {
      const b = document.querySelector('button[aria-label*="Send" i], button[aria-label*="Отправ" i]');
      if (b && !b.disabled) { b.click(); sent = true; } else await sleep(500);
    }
    CSBridge.onHandoff(sent ? 'ok' : 'nosend');
  } catch (e) {
    CSBridge.onHandoff('error');
  }
})();
