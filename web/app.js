'use strict';

/*
 * DiscussIt web client. Talks REST to auth-service and a single WebSocket to a gateway pod.
 * All user-provided text is rendered with textContent - never innerHTML.
 */
const state = {
    token: sessionStorage.getItem('token'),
    me: null,
    ws: null,
    nonce: 0,
    guilds: new Map(),      // guildId -> guild view from chat-service
    messages: new Map(),    // channelId -> [message]
    currentGuild: null,
    currentChannel: null,
    notifications: [],
    reconnectDelay: 1000,
    pendingInvite: null,
};

const $ = (id) => document.getElementById(id);

function el(tag, text, className) {
    const node = document.createElement(tag);
    if (text !== undefined && text !== null) node.textContent = text;
    if (className) node.className = className;
    return node;
}

/* ---------- auth ---------- */

let registering = false;

$('auth-toggle').addEventListener('click', () => {
    registering = !registering;
    $('email-row').hidden = !registering;
    $('email-row').querySelector('input').required = registering;
    $('auth-submit').textContent = registering ? 'Register' : 'Log in';
    $('auth-toggle').textContent = registering ? 'Have an account? Log in' : 'Need an account? Register';
});

$('auth-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const form = new FormData(e.target);
    const body = { username: form.get('username'), password: form.get('password') };
    if (registering) body.email = form.get('email');
    $('auth-error').textContent = '';
    try {
        const res = await fetch(`/api/auth/${registering ? 'register' : 'login'}`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(body),
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) {
            $('auth-error').textContent = data.error || `Request failed (${res.status})`;
            return;
        }
        state.token = data.token;
        sessionStorage.setItem('token', data.token);
        start();
    } catch {
        $('auth-error').textContent = 'Unable to reach the server';
    }
});

$('logout').addEventListener('click', () => {
    sessionStorage.removeItem('token');
    state.token = null;
    if (state.ws) state.ws.close(1000);
    location.reload();
});

/* ---------- websocket ---------- */

function connect() {
    const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
    const ws = new WebSocket(`${scheme}://${location.host}/ws`);
    state.ws = ws;
    outbox.queue = [];
    outbox.tokens = 15;
    setStatus('connecting…');
    ws.onopen = () => ws.send(JSON.stringify({ type: 'IDENTIFY', token: state.token }));
    ws.onmessage = (msg) => {
        let event;
        try { event = JSON.parse(msg.data); } catch { return; }
        handleEvent(event);
    };
    ws.onclose = (e) => {
        if (state.ws !== ws) return;
        if (e.code === 4001) {
            sessionStorage.removeItem('token');
            location.reload();
            return;
        }
        setStatus('disconnected – retrying');
        setTimeout(connect, state.reconnectDelay);
        state.reconnectDelay = Math.min(state.reconnectDelay * 2, 30000);
    };
}

setInterval(() => {
    if (state.ws && state.ws.readyState === WebSocket.OPEN) state.ws.send('{"type":"PING"}');
}, 30000);

/*
 * The gateway closes the socket (4008) when a client exceeds its token bucket (burst 20, 5/s), so commands are
 * queued and paced slightly below that limit - e.g. one FETCH_GUILD per guild after READY.
 */
const outbox = { queue: [], tokens: 15 };

setInterval(() => {
    outbox.tokens = Math.min(15, outbox.tokens + 1);
    flushOutbox();
}, 250);

function flushOutbox() {
    while (outbox.queue.length && outbox.tokens >= 1 && state.ws && state.ws.readyState === WebSocket.OPEN) {
        outbox.tokens -= 1;
        state.ws.send(outbox.queue.shift());
    }
}

function send(type, guildId, payload) {
    if (!state.ws || state.ws.readyState !== WebSocket.OPEN) return;
    const nonce = String(++state.nonce);
    outbox.queue.push(JSON.stringify({ type, nonce, guildId, payload }));
    flushOutbox();
}

function handleEvent(event) {
    const p = event.payload || {};
    switch (event.type) {
        case 'READY':
            state.reconnectDelay = 1000;
            state.me = { id: p.userId, name: p.username };
            $('me-name').textContent = p.username;
            setStatus('');
            // Events may have been missed while disconnected: drop caches and re-fetch.
            state.messages.clear();
            state.currentChannel = null;
            (p.guildIds || []).forEach((id) => send('FETCH_GUILD', id));
            (p.notifications || []).forEach(addNotification);
            if (state.pendingInvite) {
                send('JOIN_GUILD', null, { inviteCode: state.pendingInvite });
                state.pendingInvite = null;
            }
            break;
        case 'GUILD_JOINED':
        case 'GUILD_STATE':
            state.guilds.set(p.id, p);
            renderGuilds();
            if (event.type === 'GUILD_JOINED' || state.currentGuild === p.id || state.currentGuild === null) selectGuild(p.id);
            break;
        case 'GUILD_LEFT':
            state.guilds.delete(event.guildId);
            if (state.currentGuild === event.guildId) state.currentGuild = null;
            renderGuilds();
            selectGuild(state.currentGuild ?? state.guilds.keys().next().value ?? null);
            break;
        case 'MEMBER_JOINED': {
            const g = state.guilds.get(event.guildId);
            if (g && !g.members.some((m) => m.userId === p.userId)) g.members.push(p);
            if (state.currentGuild === event.guildId) renderMembers();
            break;
        }
        case 'MEMBER_LEFT': {
            const g = state.guilds.get(event.guildId);
            if (g) g.members = g.members.filter((m) => m.userId !== p.userId);
            if (state.currentGuild === event.guildId) renderMembers();
            break;
        }
        case 'CHANNEL_CREATED':
        case 'ACL_UPDATED':
            // Permissions/visibility may have changed - refresh our view of the guild.
            send('FETCH_GUILD', event.guildId);
            break;
        case 'MESSAGE_CREATED': {
            const list = state.messages.get(p.channelId);
            if (list) list.push(p);
            if (state.currentChannel === p.channelId) appendMessage(p);
            break;
        }
        case 'MESSAGES':
            state.messages.set(p.channelId, p.messages || []);
            if (state.currentChannel === p.channelId) renderMessages();
            break;
        case 'INVITE_CREATED': {
            const link = `${location.origin}/#invite=${p.code}`;
            navigator.clipboard?.writeText(link).catch(() => {});
            window.prompt('Invite link (copied to clipboard):', link);
            break;
        }
        case 'PAGE_UPDATED':
            setStatus('Public page saved');
            break;
        case 'VOICE_STATE':
            setStatus(`user ${p.userId} ${p.joined ? 'joined' : 'left'} voice`);
            break;
        case 'ERROR':
            setStatus(`Error: ${p.message || p.code}`);
            break;
        default:
            break;
    }
}

/* ---------- rendering ---------- */

function setStatus(text) {
    $('status').textContent = text;
}

function renderGuilds() {
    const nav = $('guild-list');
    nav.querySelectorAll('.guild-icon:not(.add)').forEach((n) => n.remove());
    for (const g of state.guilds.values()) {
        const btn = el('button', g.name.slice(0, 2).toUpperCase(), 'guild-icon');
        btn.title = g.name;
        if (g.id === state.currentGuild) btn.classList.add('active');
        btn.addEventListener('click', () => selectGuild(g.id));
        nav.insertBefore(btn, $('create-guild'));
    }
}

function selectGuild(guildId) {
    state.currentGuild = guildId;
    const g = state.guilds.get(guildId);
    $('guild-name').textContent = g ? g.name : 'No guild selected';
    $('guild-actions').hidden = !g;
    if (g) {
        const perms = new Set(g.permissions || []);
        const owner = g.ownerId === state.me?.id;
        $('create-channel').hidden = !perms.has('MANAGE_CHANNELS');
        $('create-invite').hidden = !perms.has('CREATE_INVITE');
        $('edit-page').hidden = !perms.has('MANAGE_PAGE');
        $('leave-guild').hidden = owner;
    }
    renderGuilds();
    renderChannels();
    renderMembers();
    const textChannels = g ? g.channels.filter((c) => c.type === 'TEXT') : [];
    if (!g || !g.channels.some((c) => c.id === state.currentChannel)) {
        selectChannel(textChannels.length ? textChannels[0].id : null);
    }
}

function renderChannels() {
    const ul = $('channel-list');
    ul.replaceChildren();
    const g = state.guilds.get(state.currentGuild);
    if (!g) return;
    for (const c of g.channels) {
        const li = el('li', `${c.type === 'VOICE' ? '🔊 ' : '# '}${c.name}`, 'channel');
        if (c.id === state.currentChannel) li.classList.add('active');
        if (c.type === 'TEXT') li.addEventListener('click', () => selectChannel(c.id));
        else li.title = 'Voice is provided by the media service (coming soon)';
        ul.appendChild(li);
    }
}

function renderMembers() {
    const ul = $('member-list');
    ul.replaceChildren();
    const g = state.guilds.get(state.currentGuild);
    if (!g) return;
    for (const m of g.members) {
        const li = el('li', m.username);
        if (m.userId === g.ownerId) li.appendChild(el('span', ' 👑'));
        li.title = `Mention with <@${m.userId}>`;
        li.addEventListener('click', () => {
            const input = $('message-input');
            input.value += `<@${m.userId}> `;
            input.focus();
        });
        ul.appendChild(li);
    }
}

function selectChannel(channelId) {
    state.currentChannel = channelId;
    const g = state.guilds.get(state.currentGuild);
    const channel = g?.channels.find((c) => c.id === channelId);
    $('channel-name').textContent = channel ? `# ${channel.name}` : '';
    const canSend = channel && (channel.permissions || g.permissions || []).includes('SEND_MESSAGES');
    $('message-form').hidden = !canSend;
    renderChannels();
    if (channel && !state.messages.has(channelId)) send('FETCH_MESSAGES', g.id, { channelId, limit: 50 });
    renderMessages();
}

function renderMessages() {
    const ol = $('messages');
    ol.replaceChildren();
    (state.messages.get(state.currentChannel) || []).forEach(appendMessage);
}

function displayContent(content) {
    const g = state.guilds.get(state.currentGuild);
    return content.replace(/<@(\d+)>/g, (match, id) => {
        const member = g?.members.find((m) => String(m.userId) === id);
        return member ? `@${member.username}` : match;
    });
}

function appendMessage(m) {
    const li = el('li', null, 'message');
    if (state.me && m.content.includes(`<@${state.me.id}>`)) li.classList.add('mention');
    const meta = el('div', null, 'meta');
    meta.appendChild(el('strong', m.authorName));
    meta.appendChild(el('time', new Date(m.createdAt).toLocaleString()));
    li.appendChild(meta);
    li.appendChild(el('p', displayContent(m.content)));
    $('messages').appendChild(li);
    li.scrollIntoView({ block: 'end' });
}

/* ---------- notifications ---------- */

function addNotification(n) {
    state.notifications.unshift(n);
    $('notification-count').textContent = String(state.notifications.length);
    const li = el('li', `${n.authorName} mentioned you in ${n.guildName} #${n.channelName}: ${n.excerpt}`);
    $('notification-list').prepend(li);
    if ('Notification' in window && Notification.permission === 'granted') {
        new Notification(`${n.authorName} in ${n.guildName}`, { body: n.excerpt });
    }
}

$('notifications-btn').addEventListener('click', () => {
    if ('Notification' in window && Notification.permission === 'default') Notification.requestPermission();
    $('notifications-dialog').showModal();
});

/* ---------- actions ---------- */

$('message-form').addEventListener('submit', (e) => {
    e.preventDefault();
    const input = $('message-input');
    const content = input.value.trim();
    if (!content || state.currentChannel === null) return;
    send('SEND_MESSAGE', state.currentGuild, { channelId: state.currentChannel, content });
    input.value = '';
});

$('create-guild').addEventListener('click', () => {
    const name = window.prompt('Guild name');
    if (name && name.trim()) send('CREATE_GUILD', null, { name: name.trim() });
});

$('create-channel').addEventListener('click', () => {
    const name = window.prompt('Channel name');
    if (name && name.trim()) send('CREATE_CHANNEL', state.currentGuild, { name: name.trim(), type: 'TEXT' });
});

$('create-invite').addEventListener('click', () => send('CREATE_INVITE', state.currentGuild, {}));

$('leave-guild').addEventListener('click', () => {
    if (window.confirm('Leave this guild?')) send('LEAVE_GUILD', state.currentGuild, {});
});

$('edit-page').addEventListener('click', () => {
    const g = state.guilds.get(state.currentGuild);
    const form = $('page-form');
    if (!form.elements.title.value) form.elements.title.value = g.name;
    const link = $('page-link');
    link.replaceChildren();
    const a = el('a', `${location.origin}/g/${g.id}`);
    a.href = `/g/${g.id}`;
    a.target = '_blank';
    a.rel = 'noopener';
    link.appendChild(a);
    $('page-dialog').showModal();
});

$('page-dialog').addEventListener('close', () => {
    if ($('page-dialog').returnValue !== 'save') return;
    const f = $('page-form').elements;
    send('UPDATE_PAGE', state.currentGuild, {
        title: f.title.value,
        tagline: f.tagline.value,
        description: f.description.value,
        accentColor: f.accentColor.value,
        bannerUrl: f.bannerUrl.value,
        inviteCode: f.inviteCode.value,
        published: f.published.checked,
    });
});

/* ---------- boot ---------- */

function start() {
    $('auth-view').hidden = true;
    $('app-view').hidden = false;
    connect();
}

const inviteMatch = /^#invite=([A-Za-z0-9]{1,16})$/.exec(location.hash);
if (inviteMatch) {
    state.pendingInvite = inviteMatch[1];
    history.replaceState(null, '', location.pathname);
}
if (state.token) start();
