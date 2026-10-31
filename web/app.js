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
    voice: {
        selectedChannelId: null,
        channelId: null,
        sessionId: null,
        resumeHandle: null,
        canSpeak: false,
        canVideo: false,
        sdk: null,
        sdkClient: null,
        disposers: [],
        tracks: new Map(),
        remoteSources: new Map(),
        roster: [],
        rosterAuthoritative: false,
        audioContext: null,
        audioSubscription: null,
        audioPresentation: null,
        pending: new Map(),
        connected: false,
        operationGeneration: 0,
    },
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

$('logout').addEventListener('click', async () => {
    if (state.voice.channelId) requestVoice('VOICE_LEAVE', state.voice.channelId, {}, 'leave');
    await closeVoiceMedia();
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
    return nonce;
}

function requestVoice(type, channelId, payload, kind = type) {
    const nonce = send(type, null, payload);
    if (nonce) state.voice.pending.set(nonce, {
        type,
        kind,
        channelId,
        generation: state.voice.operationGeneration,
    });
    return nonce;
}

function renderVoiceControls() {
    const voice = state.voice;
    const sameChannel = Number(voice.channelId) === Number(voice.selectedChannelId);
    const activeElsewhere = voice.sessionId && !sameChannel;
    $('voice-join').disabled = Boolean(voice.sessionId) || !state.token
        || [...voice.pending.values()].some((p) => p.kind === 'VOICE_CONNECT');
    $('voice-join').textContent = activeElsewhere ? 'Already in another voice channel' : 'Join voice';
    $('voice-leave').disabled = !voice.sessionId;
    $('voice-mute').disabled = !voice.connected || !voice.canSpeak;
    $('voice-camera').disabled = !voice.connected || !voice.canVideo;
    $('voice-screen').disabled = !voice.connected || !voice.canVideo;
    const microphone = voice.tracks.get('microphone');
    $('voice-mute').textContent = microphone ? (microphone.muted ? 'Unmute microphone' : 'Mute microphone')
        : 'Start microphone';
    $('voice-mute').setAttribute('aria-pressed', String(Boolean(microphone && !microphone.muted)));
    $('voice-camera').textContent = voice.tracks.has('camera') ? 'Stop camera' : 'Start camera';
    $('voice-camera').setAttribute('aria-pressed', String(voice.tracks.has('camera')));
    $('voice-screen').textContent = voice.tracks.has('screen') ? 'Stop screen share' : 'Share screen';
    $('voice-screen').setAttribute('aria-pressed', String(voice.tracks.has('screen')));
}

function renderVoiceRoster() {
    const container = $('voice-participants');
    container.replaceChildren();
    for (const participant of state.voice.roster) {
        const sources = (participant.media || []).filter((source) =>
            source.state === 'ACTIVE' && source.mediaKind === 'video' && source.streamId);
        const tile = el('section', null, 'voice-tile');
        tile.setAttribute('aria-label', `Voice participant ${participant.userId}`);
        tile.appendChild(el('p', `Participant ${participant.userId} · ${participant.state}`));
        if (sources.length) {
            for (const source of sources) {
                const remote = state.voice.remoteSources.get(source.streamId);
                if (remote?.canvas) tile.appendChild(remote.canvas);
            }
        } else {
            tile.appendChild(el('p', 'No active video'));
        }
        container.appendChild(tile);
    }
}

async function prepareVoiceClient() {
    const Client = await DiscussItVoice.loadSdk();
    await DiscussItVoice.probeCapabilities(Client);
    state.voice.sdkClient = Client;
    if (!state.voice.audioContext || state.voice.audioContext.state === 'closed') {
        state.voice.audioContext = new AudioContext();
    }
    await state.voice.audioContext.resume();
    return Client;
}

function registerVoiceEvents(session) {
    const handlers = {
        'connection-state': (event) => {
            state.voice.connected = event.state === 'connected';
            const labels = {
                connecting: 'Connecting to voice…',
                connected: 'Connected to voice.',
                reconnecting: 'Voice is reconnecting…',
                disconnected: 'Voice connection lost.',
                closed: 'Voice connection closed.',
            };
            $('voice-status').textContent = labels[event.state] || 'Voice state changed.';
            renderVoiceControls();
            if (event.state === 'connected') {
                subscribeToRoomAudio();
                requestVoice('FETCH_VOICE_ROSTER', state.voice.channelId, {}, 'roster');
            }
            if (event.state === 'closed' && event.reason !== 'local-close') {
                state.voice.connected = false;
                renderVoiceControls();
            }
        },
        'credentials-required': () => {
            if (state.voice.resumeHandle && ![...state.voice.pending.values()].some((p) => p.kind === 'credential')) {
                requestVoice('VOICE_RESUME', state.voice.channelId,
                    { resumeHandle: state.voice.resumeHandle }, 'credential');
            }
        },
        'local-source-state': (event) => {
            const labels = {
                starting: `Starting ${event.sourceKind}…`,
                publishing: `${event.sourceKind} is on.`,
                stopping: `Stopping ${event.sourceKind}…`,
                stopped: `${event.sourceKind} is off.`,
                failed: `${event.sourceKind} could not start.`,
            };
            $('voice-status').textContent = labels[event.state] || 'Local media changed.';
            if (event.state === 'failed') $('voice-error').textContent = event.errorCode || 'Media publishing failed.';
        },
        'remote-video-source': (event) => {
            if (event.state === 'ended') {
                stopRemoteSource(event.streamId);
                return;
            }
            state.voice.remoteSources.set(event.streamId, {
                source: event,
                subscription: null,
                presentation: null,
                canvas: null,
                requesting: false,
            });
            syncRemoteSources();
        },
        'subscription-state': (event) => {
            if (event.state === 'failed') {
                $('voice-error').textContent = event.errorCode || 'Media subscription failed.';
            }
        },
        'presentation-state': (event) => {
            if (event.state === 'blocked' || event.state === 'failed') {
                $('voice-error').textContent = event.reason || 'Media playback was blocked.';
                $('voice-status').textContent = 'Media is connected, but playback needs attention.';
            }
        },
        error: (event) => {
            $('voice-error').textContent = event.code || 'Media operation failed.';
            $('voice-status').textContent = `${event.operation || 'Media'} failed.`;
        },
    };
    for (const [name, handler] of Object.entries(handlers)) {
        state.voice.disposers.push(session.on(name, handler));
    }
}

async function handleVoiceSession(event, payload) {
    const pending = state.voice.pending.get(String(event.nonce || ''));
    if (pending) state.voice.pending.delete(String(event.nonce));
    if (pending && pending.generation !== state.voice.operationGeneration
        && pending.kind !== 'leave') {
        if (payload.channelId) requestVoice('VOICE_LEAVE', payload.channelId, {}, 'leave');
        return;
    }
    if (payload.state === 'ENDED') {
        clearVoiceSession();
        $('voice-status').textContent = 'Voice session ended.';
        return;
    }
    if (payload.state === 'END_REQUESTED') {
        state.voice.channelId = payload.channelId;
        state.voice.sessionId = payload.voiceSessionId;
        state.voice.resumeHandle = payload.resumeHandle || state.voice.resumeHandle;
        void closeVoiceMedia();
        $('voice-status').textContent = 'Voice session is ending.';
        renderVoiceControls();
        return;
    }
    state.voice.channelId = payload.channelId;
    state.voice.sessionId = payload.voiceSessionId;
    state.voice.resumeHandle = payload.resumeHandle || state.voice.resumeHandle;
    state.voice.canSpeak = Boolean(payload.canSpeak);
    state.voice.canVideo = Boolean(payload.canVideo);
    $('voice-error').textContent = '';
    if (!payload.clientConnection) {
        if (payload.state === 'JOINED' && state.voice.sdk) {
            $('voice-status').textContent = 'Your media connection is still joined; no new credential was issued.';
        } else {
            $('voice-status').textContent = `Voice session: ${payload.state || 'unknown'}.`;
        }
        renderVoiceControls();
        return;
    }
    if (!payload.credentialGeneration || !payload.sessionId || !payload.roomEpoch) {
        $('voice-error').textContent = 'The voice service returned incomplete connection setup.';
        $('voice-status').textContent = 'Voice setup was rejected.';
        requestVoice('VOICE_LEAVE', payload.channelId, {}, 'leave');
        return;
    }
    try {
        const Client = state.voice.sdkClient || await prepareVoiceClient();
        const setup = {
            signalingUrl: payload.clientConnection.signalingUrl,
            tokenExpiresAt: payload.clientConnection.tokenExpiresAt,
            credentialGeneration: payload.credentialGeneration,
            sessionId: payload.sessionId,
            roomEpoch: payload.roomEpoch,
        };
        if (state.voice.sdk) {
            await state.voice.sdk.resume(setup);
        } else {
            const session = Client.createSession({
                sessionId: payload.sessionId,
                roomEpoch: payload.roomEpoch,
                credentialGeneration: payload.credentialGeneration,
                clientConnection: payload.clientConnection,
                transport: 'websocket',
            });
            state.voice.sdk = session;
            registerVoiceEvents(session);
            await session.connect();
        }
    } catch (error) {
        $('voice-error').textContent = error?.message || 'Unable to connect to the media service.';
        $('voice-status').textContent = 'Voice connection failed.';
        return;
    }
    $('voice-status').textContent = 'Voice connection requested…';
    renderVoiceControls();
    requestVoice('FETCH_VOICE_ROSTER', payload.channelId, {}, 'roster');
}

async function subscribeToRoomAudio() {
    const voice = state.voice;
    if (!voice.sdk || !voice.connected || voice.audioSubscription || !voice.audioContext) return;
    try {
        const descriptor = await voice.sdk.subscribeAudio();
        voice.audioSubscription = descriptor;
        voice.audioPresentation = voice.sdk.attachAudio(descriptor.subscriptionId, voice.audioContext);
    } catch (error) {
        $('voice-error').textContent = error?.message || 'Unable to subscribe to room audio.';
    }
}

function authorizedSource(streamId, eventSource) {
    for (const participant of state.voice.roster) {
        const source = (participant.media || []).find((item) => item.state === 'ACTIVE'
            && item.mediaKind === 'video'
            && item.streamId === streamId
            && item.sourceId === eventSource.sourceId
            && item.sourceKind === eventSource.sourceKind);
        if (source) return { participant, source };
    }
    return null;
}

function syncRemoteSources() {
    const voice = state.voice;
    if (!voice.sdk || !voice.connected) return;
    for (const [streamId, remote] of voice.remoteSources) {
        const projection = authorizedSource(streamId, remote.source);
        if (!projection) {
            if (voice.rosterAuthoritative) stopRemoteSource(streamId);
            continue;
        }
        if (remote.subscription || remote.requesting) continue;
        remote.requesting = true;
        remote.canvas = document.createElement('canvas');
        remote.canvas.width = 640;
        remote.canvas.height = 360;
        remote.canvas.setAttribute('aria-label', `${projection.source.sourceKind} video`);
        voice.sdk.subscribeVideo(streamId).then((descriptor) => {
            if (!voice.remoteSources.has(streamId) || !authorizedSource(streamId, remote.source)) {
                void voice.sdk.unsubscribe(descriptor.subscriptionId);
                return;
            }
            remote.subscription = descriptor;
            remote.presentation = voice.sdk.attachVideo(descriptor.subscriptionId, remote.canvas);
            renderVoiceRoster();
        }).catch((error) => {
            $('voice-error').textContent = error?.message || 'Unable to subscribe to remote video.';
        }).finally(() => {
            remote.requesting = false;
        });
    }
    renderVoiceRoster();
}

function stopRemoteSource(streamId) {
    const remote = state.voice.remoteSources.get(streamId);
    if (!remote) return;
    state.voice.remoteSources.delete(streamId);
    if (remote.presentation) remote.presentation.detach();
    if (remote.subscription && state.voice.sdk) {
        void state.voice.sdk.unsubscribe(remote.subscription.subscriptionId).catch(() => {
            $('voice-error').textContent = 'Unable to stop a remote video subscription.';
        });
    }
    renderVoiceRoster();
}

async function stopLocalSource(sourceKind) {
    const entry = state.voice.tracks.get(sourceKind);
    if (!entry) return;
    state.voice.tracks.delete(sourceKind);
    try {
        await state.voice.sdk?.stopPublishing(entry.sourceId);
    } catch {
        $('voice-error').textContent = `Unable to stop ${sourceKind}.`;
    }
    entry.stream.getTracks().forEach((track) => track.stop());
    renderVoiceControls();
}

async function closeVoiceMedia() {
    const voice = state.voice;
    voice.connected = false;
    for (const dispose of voice.disposers.splice(0)) {
        try { dispose(); } catch { /* Listener cleanup is best effort. */ }
    }
    for (const streamId of [...voice.remoteSources.keys()]) stopRemoteSource(streamId);
    for (const [kind] of [...voice.tracks]) await stopLocalSource(kind);
    if (voice.audioPresentation) voice.audioPresentation.detach();
    if (voice.audioSubscription && voice.sdk) {
        try { await voice.sdk.unsubscribe(voice.audioSubscription.subscriptionId); } catch { /* Continue local cleanup. */ }
    }
    if (voice.sdk) {
        try { await voice.sdk.close(); } catch { /* Local cleanup continues. */ }
    }
    voice.sdk = null;
    voice.audioSubscription = null;
    voice.audioPresentation = null;
    if (voice.audioContext && voice.audioContext.state !== 'closed') {
        await voice.audioContext.close().catch(() => {});
    }
    voice.audioContext = null;
}

function clearVoiceSession(clearHandle = true) {
    state.voice.operationGeneration += 1;
    void closeVoiceMedia();
    state.voice.sessionId = null;
    state.voice.channelId = null;
    state.voice.canSpeak = false;
    state.voice.canVideo = false;
    state.voice.roster = [];
    state.voice.rosterAuthoritative = false;
    if (clearHandle) state.voice.resumeHandle = null;
    renderVoiceRoster();
    renderVoiceControls();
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
            if (state.voice.resumeHandle && state.voice.channelId) {
                requestVoice('VOICE_RESUME', state.voice.channelId, { resumeHandle: state.voice.resumeHandle });
            }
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
            if (state.voice.selectedChannelId) {
                requestVoice('FETCH_VOICE_ROSTER', state.voice.selectedChannelId, {}, 'roster');
            }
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
            if (Number(p.channelId) === Number(state.voice.selectedChannelId)) {
                requestVoice('FETCH_VOICE_ROSTER', state.voice.selectedChannelId, {}, 'roster');
            }
            break;
        case 'VOICE_SESSION':
            handleVoiceSession(event, p);
            break;
        case 'VOICE_ROSTER':
            if (Number(p.channelId) === Number(state.voice.selectedChannelId)) {
                state.voice.roster = p.participants || [];
                state.voice.rosterAuthoritative = true;
                renderVoiceRoster();
                syncRemoteSources();
            }
            break;
        case 'ERROR': {
            const pending = state.voice.pending.get(String(event.nonce || ''));
            if (pending) {
                state.voice.pending.delete(String(event.nonce));
                const message = p.message || p.code || 'Voice request failed';
                $('voice-error').textContent = message;
                $('voice-status').textContent = message;
                renderVoiceControls();
                if (['VOICE_NOT_FOUND', 'VOICE_SESSION_EXPIRED'].includes(p.code)) {
                    clearVoiceSession(false);
                }
            } else {
                setStatus(`Error: ${p.message || p.code}`);
            }
            break;
        }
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
        li.tabIndex = 0;
        li.setAttribute('role', 'button');
        if (c.id === state.currentChannel) li.classList.add('active');
        const select = () => c.type === 'VOICE' ? selectVoiceChannel(c) : selectChannel(c.id);
        li.addEventListener('click', select);
        li.addEventListener('keydown', (event) => {
            if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault();
                select();
            }
        });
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
    $('voice-panel').hidden = true;
    const g = state.guilds.get(state.currentGuild);
    const channel = g?.channels.find((c) => c.id === channelId);
    $('channel-name').textContent = channel ? `# ${channel.name}` : '';
    const canSend = channel && (channel.permissions || g.permissions || []).includes('SEND_MESSAGES');
    $('message-form').hidden = !canSend;
    renderChannels();
    if (channel && !state.messages.has(channelId)) send('FETCH_MESSAGES', g.id, { channelId, limit: 50 });
    renderMessages();
}

function selectVoiceChannel(channel) {
    const changed = Number(state.voice.selectedChannelId) !== Number(channel.id);
    state.currentChannel = channel.id;
    state.voice.selectedChannelId = channel.id;
    $('channel-name').textContent = `🔊 ${channel.name}`;
    $('message-form').hidden = true;
    $('voice-panel').hidden = false;
    if (changed) {
        state.voice.roster = [];
        state.voice.rosterAuthoritative = false;
        renderVoiceRoster();
        requestVoice('FETCH_VOICE_ROSTER', channel.id, {}, 'roster');
    }
    renderChannels();
    renderVoiceControls();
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

$('voice-join').addEventListener('click', async () => {
    $('voice-error').textContent = '';
    $('voice-status').textContent = 'Checking browser media support…';
    try {
        await prepareVoiceClient();
        state.voice.operationGeneration += 1;
        requestVoice('VOICE_CONNECT', state.voice.selectedChannelId, {}, 'VOICE_CONNECT');
        $('voice-status').textContent = 'Requesting voice access…';
        renderVoiceControls();
    } catch (error) {
        $('voice-error').textContent = error?.message || 'Voice is unavailable in this browser.';
        $('voice-status').textContent = 'Voice connection was not started.';
    }
});

$('voice-leave').addEventListener('click', () => {
    const channelId = state.voice.channelId;
    state.voice.operationGeneration += 1;
    for (const [nonce, pending] of state.voice.pending) {
        if (pending.kind !== 'leave') state.voice.pending.delete(nonce);
    }
    if (channelId) requestVoice('VOICE_LEAVE', channelId, {}, 'leave');
    clearVoiceSession();
    $('voice-status').textContent = 'Leaving voice…';
});

$('voice-mute').addEventListener('click', async () => {
    const existing = state.voice.tracks.get('microphone');
    if (existing) {
        existing.muted = !existing.muted;
        existing.stream.getAudioTracks().forEach((track) => { track.enabled = !existing.muted; });
        $('voice-status').textContent = existing.muted ? 'Microphone muted.' : 'Microphone unmuted.';
        renderVoiceControls();
        return;
    }
    let stream;
    try {
        stream = await navigator.mediaDevices.getUserMedia({ audio: true, video: false });
        const track = stream.getAudioTracks()[0];
        if (!track) throw new Error('No microphone track was provided.');
        const sourceId = crypto.randomUUID();
        await state.voice.sdk.publishAudio(track, { sourceId });
        state.voice.tracks.set('microphone', { stream, sourceId, muted: false });
        track.addEventListener('ended', () => { void stopLocalSource('microphone'); }, { once: true });
        $('voice-status').textContent = 'Microphone is on.';
        renderVoiceControls();
    } catch (error) {
        stream?.getTracks().forEach((track) => track.stop());
        $('voice-error').textContent = error?.message || 'Microphone access or publishing failed.';
    }
});

$('voice-camera').addEventListener('click', async () => {
    if (state.voice.tracks.has('camera')) {
        await stopLocalSource('camera');
        return;
    }
    let stream;
    try {
        stream = await navigator.mediaDevices.getUserMedia({ audio: false, video: true });
        const track = stream.getVideoTracks()[0];
        if (!track) throw new Error('No camera track was provided.');
        const sourceId = crypto.randomUUID();
        await state.voice.sdk.publishVideo(track, { sourceId, sourceKind: 'camera' });
        state.voice.tracks.set('camera', { stream, sourceId });
        track.addEventListener('ended', () => { void stopLocalSource('camera'); }, { once: true });
        $('voice-status').textContent = 'Camera is on.';
        renderVoiceControls();
    } catch (error) {
        stream?.getTracks().forEach((track) => track.stop());
        $('voice-error').textContent = error?.message || 'Camera access or publishing failed.';
    }
});

$('voice-screen').addEventListener('click', async () => {
    if (state.voice.tracks.has('screen')) {
        await stopLocalSource('screen');
        return;
    }
    let stream;
    try {
        stream = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false });
        const track = stream.getVideoTracks()[0];
        if (!track) throw new Error('No screen video track was provided.');
        const sourceId = crypto.randomUUID();
        await state.voice.sdk.publishVideo(track, { sourceId, sourceKind: 'screen' });
        state.voice.tracks.set('screen', { stream, sourceId });
        track.addEventListener('ended', () => { void stopLocalSource('screen'); }, { once: true });
        $('voice-status').textContent = 'Screen sharing is on.';
        renderVoiceControls();
    } catch (error) {
        stream?.getTracks().forEach((track) => track.stop());
        $('voice-error').textContent = error?.message || 'Screen capture or publishing failed.';
    }
});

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
