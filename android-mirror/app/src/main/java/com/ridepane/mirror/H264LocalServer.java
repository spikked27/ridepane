package com.ridepane.mirror;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;

/** Serves the receiver and encoded video directly over the phone hotspot. */
final class H264LocalServer implements AutoCloseable {
    static final int PORT = 9999;
    static final String CERT_FILE = "mirror-certificate.p12";
    static final String HOST = "mirror.beantown-usa.com";
    private static final String WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private final Context context;
    private final String pin;
    private volatile HardwareAvcEncoder encoder;
    private final AtomicInteger clients = new AtomicInteger();
    private ServerSocket listener;
    private String origin;
    private volatile boolean closed;
    private volatile String config;

    H264LocalServer(Context context, String pin) {
        this.context = context;
        this.pin = pin;
    }

    void setEncoder(HardwareAvcEncoder encoder) { this.encoder = encoder; }

    static String address(Context context) {
        return context.getFileStreamPath(CERT_FILE).isFile() ? "https://" + HOST + ":" + PORT
                : "http://" + AliasVpnService.ADDRESS + ":8080";
    }

    private ServerSocket tlsListener() throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        char[] password = new char[0];
        try (InputStream input = context.openFileInput(CERT_FILE)) { store.load(input, password); }
        X509Certificate certificate = (X509Certificate) store.getCertificate("mirror");
        if (certificate == null) throw new IllegalStateException("Mirror certificate has no server key");
        certificate.checkValidity();
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, password);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        SSLServerSocket secure = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket(PORT, 4);
        secure.setEnabledProtocols(new String[]{"TLSv1.2", "TLSv1.3"});
        return secure;
    }

    void start() throws Exception {
        origin = address(context);
        listener = origin.startsWith("https:") ? tlsListener() : new ServerSocket(8080, 4);
        Thread accept = new Thread(() -> {
            while (!closed) try {
                Socket socket = listener.accept();
                if (!AliasVpnService.ADDRESS.equals(socket.getLocalAddress().getHostAddress())) {
                    socket.close();
                    continue;
                }
                socket.setTcpNoDelay(true);
                if (clients.incrementAndGet() > 10) { clients.decrementAndGet(); socket.close(); continue; }
                Thread client = new Thread(() -> {
                    try { handle(socket); }
                    finally { clients.decrementAndGet(); }
                }, "Ridepane secure browser");
                client.setDaemon(true); client.start();
            } catch (Exception error) {
                if (!closed) Log.w("RidepaneMirror", "Secure browser connection failed", error);
            }
        }, "Ridepane secure listener");
        accept.setDaemon(true); accept.start();
    }

    void config(String codec, int width, int height) {
        config = "{\"type\":\"config\",\"codec\":\"" + codec + "\",\"width\":" + width
                + ",\"height\":" + height + "}";
    }

    private void handle(Socket socket) {
        try (socket) {
            socket.setSoTimeout(10000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            String request = line(in);
            if (request == null) return;
            String[] parts = request.split(" ");
            if (parts.length != 3 || !"GET".equals(parts[0]) || parts[1].length() > 256) {
                response(out, 400, "text/plain", new byte[0]); return;
            }
            String key = null;
            boolean upgrade = false;
            String clientOrigin = null;
            for (int i = 0; i < 50; i++) {
                String header = line(in);
                if (header == null) return;
                if (header.isEmpty()) break;
                if (header.regionMatches(true, 0, "Sec-WebSocket-Key:", 0, 18)) key = header.substring(18).trim();
                if (header.regionMatches(true, 0, "Upgrade:", 0, 8)) upgrade = "websocket".equalsIgnoreCase(header.substring(8).trim());
                if (header.regionMatches(true, 0, "Origin:", 0, 7)) clientOrigin = header.substring(7).trim();
            }
            Uri uri = Uri.parse(parts[1]);
            String route = uri.getPath();
            if ("/".equals(route)) {
                try (InputStream asset = context.getAssets().open("mirror-h264.html")) {
                    response(out, 200, "text/html; charset=utf-8", readAll(asset));
                }
            } else if ("/receiver.js".equals(route) || (route.startsWith("/h26x/")
                    && !route.contains("..") && !route.endsWith("/"))) {
                try (InputStream asset = context.getAssets().open(route.substring(1))) {
                    response(out, 200, route.endsWith(".wasm") ? "application/wasm" : "text/javascript", readAll(asset));
                }
            } else if ("/icon.png".equals(route)) {
                try (InputStream asset = context.getAssets().open("icon.png")) {
                    response(out, 200, "image/png", readAll(asset));
                }
            } else if ("/status".equals(route)) {
                if (!pin.equals(uri.getQueryParameter("pin"))) { response(out, 403, "text/plain", new byte[0]); return; }
                String body = "{\"touch\":" + MirrorAccessibilityService.available() + ",\"fps\":"
                        + encoder.fps() + ",\"commands\":" + MirrorAccessibilityService.commandCount() + "}";
                response(out, 200, "application/json", body.getBytes(StandardCharsets.UTF_8));
            } else if ("/video".equals(route) && upgrade && key != null && key.length() <= 100) {
                if (!origin.equalsIgnoreCase(clientOrigin)) {
                    response(out, 403, "text/plain", new byte[0]); return;
                }
                if (!pin.equals(uri.getQueryParameter("pin"))) { response(out, 403, "text/plain", new byte[0]); return; }
                String accept = Base64.encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((key + WEBSOCKET_GUID).getBytes(StandardCharsets.US_ASCII)), Base64.NO_WRAP);
                out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                video(socket, in, out);
            } else response(out, 404, "text/plain", new byte[0]);
        } catch (Exception error) {
            if (!closed) Log.d("RidepaneMirror", "Browser left: " + error.getClass().getSimpleName());
        }
    }

    private void video(Socket socket, InputStream in, OutputStream out) throws Exception {
        socket.setSoTimeout(0);
        ArrayBlockingQueue<Packet> queue = new ArrayBlockingQueue<>(12);
        // A single car viewer is enough; a slow viewer must never stall the encoder.
        Viewer viewer = new Viewer(socket, out, queue);
        synchronized (this) {
            if (current != null) current.close();
            current = viewer;
        }
        if (config != null) send(out, 1, config.getBytes(StandardCharsets.UTF_8));
        if (encoder != null) encoder.requestKeyFrame();
        Thread writer = new Thread(() -> {
            try {
                while (!closed && !viewer.closed) {
                    Packet packet = queue.take();
                    if (viewer.closed) break;
                    send(out, packet.opcode, packet.payload);
                }
            } catch (Exception ignored) { viewer.close(); }
        }, "Ridepane H.264 sender");
        writer.setDaemon(true); writer.start();
        try {
            while (!closed && !viewer.closed) {
                int first = in.read();
                if (first < 0) break;
                int second = in.read();
                if (second < 0) break;
                int opcode = first & 15;
                if ((first & 0x80) == 0 || (second & 0x80) == 0) break;
                long length = second & 127;
                if (length == 126) length = (in.read() << 8) | in.read();
                else if (length == 127) {
                    length = 0;
                    for (int i = 0; i < 8; i++) length = (length << 8) | in.read();
                }
                if (length < 0 || length > 2048) break;
                byte[] mask = readExact(in, 4);
                byte[] payload = readExact(in, (int) length);
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
                if (opcode == 8) break;
                if (opcode == 9) { send(out, 10, payload); continue; }
                if (opcode != 1) continue;
                JSONObject command = new JSONObject(new String(payload, StandardCharsets.UTF_8));
                String action = command.optString("action");
                float x1 = (float) command.optDouble("x1", 0), y1 = (float) command.optDouble("y1", 0);
                float x2 = (float) command.optDouble("x2", 0), y2 = (float) command.optDouble("y2", 0);
                boolean valid = ("tap".equals(action) || "swipe".equals(action) || "back".equals(action) || "home".equals(action))
                        && Float.isFinite(x1) && Float.isFinite(y1) && Float.isFinite(x2) && Float.isFinite(y2)
                        && x1 >= 0 && x1 <= 1 && y1 >= 0 && y1 <= 1 && x2 >= 0 && x2 <= 1 && y2 >= 0 && y2 <= 1;
                boolean accepted = valid && MirrorAccessibilityService.control(action, x1, y1, x2, y2,
                        command.optLong("duration", 200));
                String ack = "{\"type\":\"touch\",\"action\":\"" + (valid ? action : "invalid")
                        + "\",\"accepted\":" + accepted + "}";
                send(out, 1, ack.getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            viewer.close();
            synchronized (this) { if (current == viewer) current = null; }
        }
    }

    private static final class Viewer {
        final Socket socket;
        final OutputStream out;
        final ArrayBlockingQueue<Packet> queue;
        volatile boolean closed;
        boolean waitingKey = true;
        Viewer(Socket socket, OutputStream out, ArrayBlockingQueue<Packet> queue) {
            this.socket = socket; this.out = out; this.queue = queue;
        }
        void close() {
            closed = true; queue.offer(new Packet(8, new byte[0]));
            try { socket.close(); } catch (Exception ignored) { }
        }
    }
    private static final class Packet {
        final int opcode;
        final byte[] payload;
        Packet(int opcode, byte[] payload) { this.opcode = opcode; this.payload = payload; }
    }
    private Viewer current;

    synchronized void offerFrame(byte[] annexB, boolean key, long presentationTimeUs) {
        Viewer viewer = current;
        if (viewer == null || viewer.closed || (viewer.waitingKey && !key)) return;
        if (key) viewer.waitingKey = false;
        byte[] packet = new byte[annexB.length + 9];
        packet[0] = (byte) (key ? 1 : 0);
        for (int i = 0; i < 8; i++) packet[1 + i] = (byte) (presentationTimeUs >>> (56 - 8 * i));
        System.arraycopy(annexB, 0, packet, 9, annexB.length);
        if (!viewer.queue.offer(new Packet(2, packet))) {
            viewer.queue.clear();
            if (config != null) viewer.queue.offer(new Packet(1, config.getBytes(StandardCharsets.UTF_8)));
            viewer.waitingKey = true;
            if (encoder != null) encoder.requestKeyFrame();
        }
    }

    synchronized void offerConfig(String codec, int width, int height) {
        config(codec, width, height);
        Viewer viewer = current;
        if (viewer != null && !viewer.closed) {
            viewer.queue.clear(); viewer.waitingKey = true;
            viewer.queue.offer(new Packet(1, config.getBytes(StandardCharsets.UTF_8)));
            if (encoder != null) encoder.requestKeyFrame();
        }
    }

    private static byte[] readExact(InputStream in, int size) throws Exception {
        byte[] bytes = new byte[size]; int offset = 0;
        while (offset < size) {
            int count = in.read(bytes, offset, size - offset);
            if (count < 0) throw new IllegalStateException("Browser disconnected");
            offset += count;
        }
        return bytes;
    }

    private static synchronized void send(OutputStream out, int opcode, byte[] payload) throws Exception {
        if (payload.length < 126) out.write(new byte[]{(byte) (0x80 | opcode), (byte) payload.length});
        else if (payload.length < 65536) out.write(new byte[]{(byte) (0x80 | opcode), 126,
                (byte) (payload.length >>> 8), (byte) payload.length});
        else out.write(new byte[]{(byte) (0x80 | opcode), 127, 0, 0, 0, 0,
                (byte) (payload.length >>> 24), (byte) (payload.length >>> 16),
                (byte) (payload.length >>> 8), (byte) payload.length});
        out.write(payload); out.flush();
    }

    private static String line(InputStream input) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') break;
            if (value != '\r') bytes.write(value);
            if (bytes.size() > 8192) throw new IllegalArgumentException("Header too long");
        }
        return value == -1 && bytes.size() == 0 ? null : new String(bytes.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static byte[] readAll(InputStream input) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192]; int count;
        while ((count = input.read(chunk)) != -1) bytes.write(chunk, 0, count);
        return bytes.toByteArray();
    }

    private static void response(OutputStream out, int status, String type, byte[] body) throws Exception {
        String phrase = status == 200 ? "OK" : status == 403 ? "Forbidden" : status == 404 ? "Not Found" : "Bad Request";
        String head = "HTTP/1.1 " + status + " " + phrase + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII)); out.write(body); out.flush();
    }

    @Override public synchronized void close() {
        closed = true;
        if (current != null) current.close();
        try { if (listener != null) listener.close(); } catch (Exception ignored) { }
    }
}
