'use strict';

const element = id => document.getElementById(id);
const video = element('screen');
let socket, muxer, polling, streamFormat, metricsSince, previousFrames, previousMs;
let waitingForKey = true;
let startupFrames = [];
let touchStart;
const status = message => { element('status').textContent = message; };

function resetPlayer(format) {
    if (streamFormat === format && muxer) return;
    if (muxer) muxer.destroy();
    streamFormat = format;
    waitingForKey = true;
    startupFrames = [];
    previousMs = null;
    previousFrames = null;
    muxer = new JMuxer({
        node: video, mode: 'video', fps: 30, flushingTime: 80,
        onReady: () => {
            const frames = startupFrames;
            startupFrames = [];
            for (const bytes of frames) feedFrame(bytes);
        },
        onUnsupportedCodec: () => fail('The browser cannot play this H.264 profile.'),
        onError: () => fail('The browser stopped decoding H.264. Reconnect to try again.')
    });
}

function fail(message) {
    clearInterval(polling);
    if (socket) {
        socket.onclose = socket.onmessage = socket.onerror = null;
        socket.close();
        socket = null;
    }
    if (muxer) { muxer.destroy(); muxer = null; }
    streamFormat = null;
    startupFrames = [];
    element('viewer').style.display = 'none';
    element('pair').style.display = 'flex';
    element('connect').disabled = false;
    element('error').textContent = message;
}

function receive(event) {
    if (typeof event.data === 'string') {
        const message = JSON.parse(event.data);
        if (message.type === 'touch') {
            status(message.action + (message.accepted ? ' accepted' : ' rejected by Android'));
        } else if (message.type === 'config') {
            if (!MediaSource.isTypeSupported('video/mp4; codecs="' + message.codec + '"')) {
                fail('This browser cannot play ' + message.codec + '.');
                return;
            }
            resetPlayer([message.codec, message.width, message.height].join('/'));
        }
        return;
    }
    const bytes = new Uint8Array(event.data);
    if (!muxer || bytes.length <= 9) return;
    if (!muxer.mseReady) {
        if (bytes[0] === 1 || startupFrames.length >= 8) startupFrames = [];
        if (bytes[0] === 1 || startupFrames.length) startupFrames.push(bytes);
        return;
    }
    feedFrame(bytes);
}

function feedFrame(bytes) {
    if (waitingForKey && bytes[0] !== 1) return;
    waitingForKey = false;
    const ms = Math.round(Number(new DataView(bytes.buffer).getBigUint64(1)) / 1000);
    const duration = previousMs === null ? 33 : Math.max(1, Math.min(250, ms - previousMs));
    previousMs = ms;
    // Each packet is one complete access unit. Terminate the final NAL for the streaming parser.
    const unit = new Uint8Array(bytes.length - 9 + 3);
    unit.set(bytes.subarray(9));
    unit[unit.length - 1] = 1;
    muxer.feed({video: unit, duration});
    const buffer = video.buffered;
    if (!video.paused && !video.seeking && buffer.length) {
        const end = buffer.end(buffer.length - 1);
        if (end - video.currentTime > 0.8) video.currentTime = Math.max(0, end - 0.18);
    }
}

async function connect() {
    const pin = element('pin').value.trim();
    if (!/^\d{6}$/.test(pin)) { element('error').textContent = 'Enter the six digits on the phone.'; return; }
    if (!window.MediaSource) { fail('This browser does not support Media Source video playback.'); return; }
    element('connect').disabled = true;
    const statusUrl = '/status?pin=' + pin;
    try {
        const response = await fetch(statusUrl, {cache: 'no-store'});
        if (!response.ok) throw Error('Check the pairing code on the phone.');
        socket = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/video?pin=' + pin);
        socket.binaryType = 'arraybuffer';
        socket.onmessage = receive;
        socket.onerror = () => fail('Cannot connect. Check the hotspot and pairing code.');
        socket.onclose = () => fail('The phone disconnected. Start sharing and reconnect.');
        socket.onopen = () => {
            element('pin').blur();
            element('pair').style.display = 'none';
            element('viewer').style.display = 'flex';
            status('Waiting for phone video…');
            let pending = false;
            previousFrames = null;
            element('meter').textContent = 'Measuring H.264 playback…';
            polling = setInterval(async () => {
                if (pending) return;
                pending = true;
                try {
                    const report = await (await fetch(statusUrl, {cache: 'no-store'})).json();
                    const now = performance.now();
                    const quality = video.getVideoPlaybackQuality?.();
                    const frames = quality && quality.totalVideoFrames - quality.droppedVideoFrames;
                    const fps = previousFrames != null && frames >= previousFrames
                        ? Math.round((frames - previousFrames) * 1000 / (now - metricsSince)) : null;
                    element('meter').textContent = 'H.264 · Phone ' + report.fps + ' fps · Screen ' +
                        (fps ?? '…') + ' fps' + (video.videoWidth ? ' · ' + video.videoWidth + '×' + video.videoHeight : '');
                    previousFrames = frames;
                    metricsSince = now;
                } catch { /* Socket reports disconnection separately. */ }
                finally { pending = false; }
            }, 1000);
        };
    } catch (error) { fail(error.message); }
}

function command(action, first, last, duration) {
    if (socket?.readyState !== WebSocket.OPEN) return;
    socket.send(JSON.stringify({action, x1:first?.x, y1:first?.y, x2:last?.x, y2:last?.y, duration}));
}
function point(event) {
    const box = video.getBoundingClientRect();
    const clamp = value => Math.max(0, Math.min(1, value));
    return {x:clamp((event.clientX - box.left) / box.width), y:clamp((event.clientY - box.top) / box.height)};
}
video.onpointerdown = event => {
    if (!event.isPrimary) return;
    video.setPointerCapture(event.pointerId);
    touchStart = {point:point(event), px:event.clientX, py:event.clientY, time:performance.now()};
};
video.onpointerup = event => {
    if (!touchStart || !event.isPrimary) return;
    const tap = Math.hypot(event.clientX - touchStart.px, event.clientY - touchStart.py) < 10;
    command(tap ? 'tap' : 'swipe', touchStart.point, point(event), Math.round(performance.now() - touchStart.time));
    touchStart = null;
};
video.onpointercancel = () => { touchStart = null; };
video.onplaying = () => { element('play').hidden = true; status('Playing'); };
video.onpause = () => { element('play').hidden = false; status('Playback paused'); };
video.onloadeddata = () => { element('play').hidden = !video.paused; };
element('connect').onclick = connect;
element('pin').onkeydown = event => { if (event.key === 'Enter' && !element('connect').disabled) connect(); };
element('play').onclick = () => video.play().catch(() => status('Playback unavailable. Try again in Park.'));
element('back').onclick = () => command('back');
element('home').onclick = () => command('home');
element('fullscreen').onclick = () => document.documentElement.requestFullscreen?.();
element('disconnect').onclick = () => fail('');
