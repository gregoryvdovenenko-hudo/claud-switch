(async () => {
  try {
    let text = '';
    const m = location.pathname.match(/\/chat\/([0-9a-f-]{36})/);
    if (m) {
      const j = async u => {
        const r = await fetch(u, { credentials: 'include', headers: { accept: 'application/json' } });
        if (!r.ok) throw new Error('HTTP ' + r.status);
        return r.json();
      };
      const orgs = await j('/api/organizations');
      const chats = orgs.filter(o => (o.capabilities || []).includes('chat'));
      for (const org of (chats.length ? chats : orgs)) {
        let c;
        try { c = await j('/api/organizations/' + org.uuid + '/chat_conversations/' + m[1] + '?tree=True&rendering_mode=messages&render_all_tools=true'); }
        catch (e) { continue; }
        const byId = new Map(c.chat_messages.map(x => [x.uuid, x]));
        let list = [];
        for (let x = byId.get(c.current_leaf_message_uuid); x; x = byId.get(x.parent_message_uuid)) list.unshift(x);
        if (!list.length) list = c.chat_messages;
        text = list.map(x => {
          const parts = (x.content || []).map(b => {
            if (b.type === 'text') return b.text;
            const i = b.type === 'tool_use' && b.input;
            const body = i && (i.file_text || i.content || i.new_str || i.command || i.code);
            return body ? '[' + b.name + ' ' + (i.path || i.title || '') + ']\n' + body : '';
          });
          for (const a of x.attachments || []) parts.push('[Вложение ' + (a.file_name || '') + ']\n' + (a.extracted_content || ''));
          for (const f of x.files || []) parts.push('[Файл «' + f.file_name + '» не перенесён, прикрепи заново]');
          return (x.sender === 'human' ? 'Пользователь: ' : 'Claude: ') + parts.filter(Boolean).join('\n');
        }).join('\n\n');
        break;
      }
    }
    if (!text) {
      const sel = '[data-testid="user-message"], .font-claude-response, [class*="font-claude-response"]';
      let nodes = [...document.querySelectorAll(sel)];
      nodes = nodes.filter(n => !nodes.some(k => k !== n && k.contains(n)));
      const out = [];
      for (const n of nodes) {
        const isU = n.matches('[data-testid="user-message"]');
        const t = (n.innerText || '').trim();
        if (t) out.push((isU ? 'Пользователь: ' : 'Claude: ') + t);
      }
      text = out.join('\n\n');
    }
    CSBridge.onChat(text);
  } catch (e) {
    CSBridge.onChat('');
  }
})();
