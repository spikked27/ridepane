import { H26xPlayer } from '/h26x/js/player.js';

const element = id => document.getElementById(id);
const screen = element('screen');
let socket, player, polling, format, startTime, touchStart;
let incoming = 0, previousIncoming = 0, previousShown = 0, previousCheck = 0;
let waitingForKey = true;
let queuedPackets = [];
const status = message => { element('status').textContent = message; };

function fail(message) {
    clearInterval(polling);
    if (socket) {
        socket.onclose = socket.onmessage = socket.onerror = null;
        socket.close();
        socket = null;
    }
    if (player) { player.destroy(); player = null; }
    format = null;
    queuedPackets = [];
    startTime = null;
    element('viewer').style.display = 'none';
    element('pair').style.display = 'flex';
    element('connect').disabled = false;
    element('error').textContent = message;
}

async function preparePlayer(message) {
    const nextFormat = [message.codec, message.width, message.height].join('/');
    if (format === nextFormat && player) return;
    format = nextFormat;
    waitingForKey = true;
    queuedPackets = [];
    startTime = null;
    if (player) player.destroy();
    previousShown = 0;
    screen.width = message.width;
    screen.height = message.height;
    try {
        const current = new H26xPlayer(screen, {
            codec: 'h264', worker: true, renderer: 'auto',
            baseUrl: '/h26x/pkg/', workerUrl: '/h26x/js/worker.js',
            maxBuffered: 6, fallbackFps: 30
        });
        player = current;
        current.onerror = error => {
            if (player === current) fail('Video decoder stopped: ' + error.message);
        };
        status('Starting browser decoder…');
        await current.openStream({timeBase: 0.001});
        if (player !== current) return;
        current.play();
        const packets = queuedPackets;
        queuedPackets = [];
        for (const packet of packets) feed(packet);
        status('Playing');
    } catch (error) {
        fail('Cannot start browser decoder: ' + error.message);
    }
}

function feed(bytes) {
    if (!player || bytes.length <= 9 || (waitingForKey && bytes[0] !== 1)) return;
    waitingForKey = false;
    const timestamp = Number(new DataView(bytes.buffer, bytes.byteOffset).getBigUint64(1));
    if (startTime === null) startTime = timestamp;
    incoming++;
    player.pushAccessUnit(bytes.subarray(9), Math.max(0, Math.round((timestamp - startTime) / 1000)));
}

function receive(event) {
    if (typeof event.data === 'string') {
        const message = JSON.parse(event.data);
        if (message.type === 'touch') {
            status(message.action + (message.accepted ? ' accepted' : ' rejected by Android'));
        } else if (message.type === 'config') {
            preparePlayer(message);
        }
        return;
    }
    const bytes = new Uint8Array(event.data);
    if (!player || bytes.length <= 9) return;
    if (player.state === 'idle') {
        if (bytes[0] === 1) queuedPackets = [];
        if (bytes[0] === 1 || queuedPackets.length) queuedPackets.push(bytes);
        if (queuedPackets.length > 60) queuedPackets = [];
        return;
    }
    feed(bytes);
}

async function connect() {
    const pin = element('pin').value.trim();
    if (!/^\d{6}$/.test(pin)) { element('error').textContent = 'Enter the six digits on the phone.'; return; }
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
            previousCheck = performance.now();
            previousIncoming = incoming;
            previousShown = 0;
            polling = setInterval(async () => {
                try {
                    const report = await (await fetch(statusUrl, {cache: 'no-store'})).json();
                    const now = performance.now();
                    const shown = player?.stats.framesShown ?? 0;
                    const duration = (now - previousCheck) / 1000;
                    const receivedFps = Math.round((incoming - previousIncoming) / duration);
                    const shownFps = Math.round((shown - previousShown) / duration);
                    element('meter').textContent = 'H.264 · Phone ' + report.fps +
                        ' fps · Received ' + receivedFps + ' fps · Screen ' + shownFps +
                        ' fps · Dropped ' + (player?.stats.framesDropped ?? 0);
                    previousIncoming = incoming;
                    previousShown = shown;
                    previousCheck = now;
                } catch { /* The socket handles connection loss. */ }
            }, 1000);
        };
    } catch (error) { fail(error.message); }
}

function command(action, first, last, duration) {
    if (socket?.readyState !== WebSocket.OPEN) return;
    socket.send(JSON.stringify({action, x1:first?.x, y1:first?.y, x2:last?.x, y2:last?.y, duration}));
}
function point(event) {
    const box = screen.getBoundingClientRect();
    const clamp = value => Math.max(0, Math.min(1, value));
    return {x:clamp((event.clientX - box.left) / box.width), y:clamp((event.clientY - box.top) / box.height)};
}
screen.onpointerdown = event => {
    if (!event.isPrimary) return;
    screen.setPointerCapture(event.pointerId);
    touchStart = {point:point(event), px:event.clientX, py:event.clientY, time:performance.now()};
};
screen.onpointerup = event => {
    if (!touchStart || !event.isPrimary) return;
    const tap = Math.hypot(event.clientX - touchStart.px, event.clientY - touchStart.py) < 10;
    command(tap ? 'tap' : 'swipe', touchStart.point, point(event), Math.round(performance.now() - touchStart.time));
    touchStart = null;
};
screen.onpointercancel = () => { touchStart = null; };
element('connect').onclick = connect;
element('pin').onkeydown = event => { if (event.key === 'Enter' && !element('connect').disabled) connect(); };
element('back').onclick = () => command('back');
element('home').onclick = () => command('home');
element('fullscreen').onclick = () => document.documentElement.requestFullscreen?.();
element('disconnect').onclick = () => fail('');
