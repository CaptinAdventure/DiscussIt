'use strict';

window.DiscussItVoice = (() => {
    let sdkPromise;

    function validIntegrity(value) {
        return typeof value === 'string' && /^sha384-[A-Za-z0-9+/]+={0,2}$/.test(value);
    }

    async function loadSdk() {
        if (sdkPromise) return sdkPromise;
        sdkPromise = (async () => {
            const response = await fetch('/media-config.json', { cache: 'no-store' });
            if (!response.ok) throw new Error('MEDIA_CONFIGURATION_UNAVAILABLE');
            const config = await response.json();
            let artifact;
            try {
                artifact = new URL(config.artifactUrl);
            } catch {
                throw new Error('MEDIA_ARTIFACT_NOT_CONFIGURED');
            }
            if (artifact.protocol !== 'https:' || artifact.origin !== config.artifactOrigin
                || !validIntegrity(config.artifactIntegrity)) {
                throw new Error('MEDIA_ARTIFACT_NOT_CONFIGURED');
            }
            if (globalThis.StreamingServerClient) return globalThis.StreamingServerClient;
            await new Promise((resolve, reject) => {
                const script = document.createElement('script');
                script.type = 'module';
                script.src = artifact.href;
                script.integrity = config.artifactIntegrity;
                script.crossOrigin = 'anonymous';
                script.referrerPolicy = 'no-referrer';
                script.onload = resolve;
                script.onerror = () => reject(new Error('MEDIA_ARTIFACT_LOAD_FAILED'));
                document.head.appendChild(script);
            });
            if (globalThis.StreamingServerClient) return globalThis.StreamingServerClient;
            await new Promise((resolve) => {
                window.addEventListener('ss-client-ready', resolve, { once: true });
                setTimeout(resolve, 0);
            });
            if (!globalThis.StreamingServerClient) throw new Error('MEDIA_ARTIFACT_INCOMPATIBLE');
            return globalThis.StreamingServerClient;
        })().catch((error) => {
            sdkPromise = null;
            throw error;
        });
        return sdkPromise;
    }

    async function probeCapabilities(Client) {
        const missing = [];
        if (!globalThis.isSecureContext) missing.push('secure context');
        if (!navigator.mediaDevices?.getUserMedia) missing.push('microphone capture');
        if (!navigator.mediaDevices?.getDisplayMedia) missing.push('screen capture');
        if (!globalThis.AudioContext) missing.push('Web Audio');
        if (!globalThis.AudioWorkletNode) missing.push('audio worklet');
        if (!globalThis.AudioEncoder || !globalThis.AudioDecoder) missing.push('WebCodecs audio');
        if (!globalThis.VideoEncoder || !globalThis.VideoDecoder) missing.push('WebCodecs video');
        if (missing.length) throw new Error(`Required browser capabilities are unavailable: ${missing.join(', ')}`);
        if (typeof Client.detectCapabilities !== 'function') {
            throw new Error('The configured media client does not provide codec capability detection.');
        }
        const report = await Client.detectCapabilities();
        if (!report || report.audio?.opus?.supported !== true || report.video?.h264?.supported !== true) {
            const reasons = [
                report?.audio?.opus?.reason,
                report?.video?.h264?.reason,
                ...(report?.reasons || []),
            ].filter(Boolean);
            throw new Error(reasons.length ? reasons.join('; ') : 'This browser cannot use the required Opus/H.264 media configuration.');
        }
        return report;
    }

    return { loadSdk, probeCapabilities };
})();
