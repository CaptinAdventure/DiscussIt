'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const { webcrypto } = require('node:crypto');

function loadApp({ mediaDevices = {} } = {}) {
    const elements = new Map();
    const makeElement = () => ({
        children: [],
        listeners: new Map(),
        classList: { add() {}, remove() {} },
        addEventListener(name, listener) { this.listeners.set(name, listener); },
        setAttribute() {},
        appendChild(node) { this.children.push(node); return node; },
        insertBefore(node) { this.children.push(node); return node; },
        replaceChildren(...nodes) { this.children = nodes; },
        querySelectorAll() { return []; },
        remove() {},
        scrollIntoView() {},
        focus() {},
        showModal() {},
        close() {},
    });
    const document = {
        getElementById(id) {
            if (!elements.has(id)) elements.set(id, makeElement());
            return elements.get(id);
        },
        createElement() { return makeElement(); },
    };
    const context = {
        document,
        navigator: { mediaDevices },
        location: { hash: '', protocol: 'https:', host: 'discussit.invalid', origin: 'https://discussit.invalid' },
        sessionStorage: { getItem() { return null; }, setItem() {}, removeItem() {} },
        history: { replaceState() {} },
        crypto: webcrypto,
        AudioContext: class {},
        Notification: undefined,
        WebSocket: { OPEN: 1 },
        setInterval() { return 1; },
        setTimeout,
        fetch() {},
        FormData: class {},
        URL,
        console,
        window: null,
    };
    context.window = context;
    const app = fs.readFileSync(path.join(__dirname, 'app.js'), 'utf8');
    vm.runInNewContext(`${app}\nglobalThis.__voiceTest = { state, syncRemoteSources, stopRemoteSource, renderVoiceRoster };`,
        context, { filename: 'app.js' });
    return { api: context.__voiceTest, elements };
}

function loadVoiceClient(config, configureScript) {
    const scripts = [];
    const context = {
        fetch: async () => ({ ok: true, async json() { return config; } }),
        document: {
            createElement() {
                return {
                    type: '',
                    src: '',
                    integrity: '',
                    crossOrigin: '',
                    referrerPolicy: '',
                    onload: null,
                    onerror: null,
                };
            },
            head: {
                appendChild(script) {
                    scripts.push(script);
                    configureScript?.(script, context);
                },
            },
        },
        navigator: { mediaDevices: { getUserMedia() {}, getDisplayMedia() {} } },
        isSecureContext: true,
        AudioContext: class {},
        AudioWorkletNode: class {},
        AudioEncoder: class {},
        AudioDecoder: class {},
        VideoEncoder: class {},
        VideoDecoder: class {},
        URL,
        setTimeout,
        window: null,
    };
    context.window = context;
    const source = fs.readFileSync(path.join(__dirname, 'voice-client.js'), 'utf8');
    vm.runInNewContext(`${source}\nglobalThis.__voiceClient = DiscussItVoice;`, context, {
        filename: 'voice-client.js',
    });
    return { client: context.__voiceClient, context, scripts };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));

test('browser loads only a configured immutable cross-origin artifact with SRI', async () => {
    const config = {
        artifactUrl: 'https://assets.example/client/v1/release/digest/register.mjs',
        artifactIntegrity: `sha384-${'A'.repeat(64)}`,
        artifactOrigin: 'https://assets.example',
    };
    const { client, context, scripts } = loadVoiceClient(config, (script, global) => {
        global.StreamingServerClient = {};
        script.onload();
    });
    await client.loadSdk();
    assert.equal(scripts.length, 1);
    assert.equal(scripts[0].type, 'module');
    assert.equal(scripts[0].src, config.artifactUrl);
    assert.equal(scripts[0].integrity, config.artifactIntegrity);
    assert.equal(scripts[0].crossOrigin, 'anonymous');
    assert.equal(scripts[0].referrerPolicy, 'no-referrer');

    const invalid = loadVoiceClient({ ...config, artifactIntegrity: '' });
    await assert.rejects(invalid.client.loadSdk(), /MEDIA_ARTIFACT_NOT_CONFIGURED/);
    assert.equal(invalid.scripts.length, 0);
});

test('capability probe rejects required codec or browser support gaps', async () => {
    const report = {
        audio: { opus: { supported: true } },
        video: { h264: { supported: true } },
    };
    const { client } = loadVoiceClient({});
    assert.equal(await client.probeCapabilities({ detectCapabilities: async () => report }), report);
    await assert.rejects(client.probeCapabilities({
        detectCapabilities: async () => ({
            ...report,
            video: { h264: { supported: false, reason: 'H264 decoder unavailable' } },
        }),
    }), /H264 decoder unavailable/);
});

test('remote video waits for an authorized stream projection and detaches plus unsubscribes', async () => {
    const { api, elements } = loadApp();
    const calls = { subscribe: [], attach: [], unsubscribe: [], detach: [] };
    api.state.voice.sdk = {
        subscribeVideo: async (streamId) => {
            calls.subscribe.push(streamId);
            return { subscriptionId: `subscription-${streamId}` };
        },
        attachVideo: (id, canvas) => {
            calls.attach.push({ id, canvas });
            return { detach: () => calls.detach.push(id) };
        },
        unsubscribe: async (id) => calls.unsubscribe.push(id),
    };
    api.state.voice.connected = true;
    const source = { streamId: 'opaque-stream', sourceId: 'opaque-source', sourceKind: 'camera' };
    api.state.voice.remoteSources.set(source.streamId, {
        source, subscription: null, presentation: null, canvas: null, requesting: false,
    });

    api.syncRemoteSources();
    assert.deepEqual(calls.subscribe, []);

    api.state.voice.roster = [{
        userId: 7,
        media: [{
            streamId: source.streamId,
            sourceId: source.sourceId,
            sourceKind: source.sourceKind,
            mediaKind: 'video',
            state: 'ACTIVE',
        }],
    }];
    api.state.voice.rosterAuthoritative = true;
    api.syncRemoteSources();
    api.syncRemoteSources();
    await flush();
    assert.deepEqual(calls.subscribe, ['opaque-stream']);
    assert.equal(calls.attach.length, 1);
    assert.ok(elements.get('voice-participants').children.length);

    api.stopRemoteSource(source.streamId);
    await flush();
    assert.deepEqual(calls.detach, ['subscription-opaque-stream']);
    assert.deepEqual(calls.unsubscribe, ['subscription-opaque-stream']);
});

test('camera and screen publishing remain independent and screen end stops only its source', async () => {
    const endedListeners = new Map();
    const stoppedTracks = [];
    const publishCalls = [];
    const stopCalls = [];
    let trackNumber = 0;
    const track = () => ({
        enabled: true,
        stop() { stoppedTracks.push(this.kind); },
        addEventListener(name, listener) { endedListeners.set(this.kind, listener); },
        kind: `track-${++trackNumber}`,
    });
    const cameraTrack = track();
    const screenTrack = track();
    const apiResult = loadApp({
        mediaDevices: {
            async getUserMedia() { return { getVideoTracks: () => [cameraTrack], getTracks: () => [cameraTrack] }; },
            async getDisplayMedia(options) {
                assert.equal(options.audio, false);
                return { getVideoTracks: () => [screenTrack], getTracks: () => [screenTrack] };
            },
        },
    });
    const { api, elements } = apiResult;
    api.state.voice.connected = true;
    api.state.voice.canVideo = true;
    api.state.voice.sdk = {
        async publishVideo(trackValue, options) {
            publishCalls.push({ track: trackValue, ...options });
        },
        async stopPublishing(sourceId) { stopCalls.push(sourceId); },
    };

    await elements.get('voice-camera').listeners.get('click')();
    await elements.get('voice-screen').listeners.get('click')();
    assert.deepEqual(publishCalls.map((call) => call.sourceKind), ['camera', 'screen']);
    assert.notEqual(publishCalls[0].sourceId, publishCalls[1].sourceId);
    assert.deepEqual([...api.state.voice.tracks.keys()], ['camera', 'screen']);

    endedListeners.get(screenTrack.kind)();
    await flush();
    await flush();
    assert.deepEqual([...api.state.voice.tracks.keys()], ['camera']);
    assert.deepEqual(stopCalls, [publishCalls[1].sourceId]);
    assert.deepEqual(stoppedTracks, [screenTrack.kind]);
});
