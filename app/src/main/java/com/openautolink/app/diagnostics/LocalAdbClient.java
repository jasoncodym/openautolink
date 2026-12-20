package com.openautolink.app.diagnostics;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

/**
 * Fork addition: a minimal ADB host-side client (classic TCP transport, RSA auth).
 *
 * The owner's head unit sets persist.adb.tcp.port, so once the factory "USB debugging"
 * switch starts adbd it also listens on the loopback interface. This lets the app on the
 * unit talk to that adbd directly. Plain JVM code (no Android classes) so it can be
 * exercised off-device.
 */
public final class LocalAdbClient implements Closeable {
    public static final int A_CNXN = 0x4e584e43;
    public static final int A_AUTH = 0x48545541;
    public static final int A_OPEN = 0x4e45504f;
    public static final int A_OKAY = 0x59414b4f;
    public static final int A_CLSE = 0x45534c43;
    public static final int A_WRTE = 0x45545257;
    public static final int A_STLS = 0x534c5453;

    static final int VERSION = 0x01000000;
    static final int MAX_DATA = 256 * 1024;
    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int AUTH_RSAPUBLICKEY = 3;
    private static final int MAX_ACCEPTED_PAYLOAD = 1024 * 1024;
    private static final int KEY_WORDS = 64; // RSA-2048
    private static final int KEY_BYTES = KEY_WORDS * 4;

    /** DER DigestInfo prefix for SHA-1; the 20-byte token is signed as if it were the digest. */
    private static final byte[] SHA1_DIGEST_INFO = {
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    };

    public interface Log { void line(String s); }

    public static final class Packet {
        public final int command;
        public final int arg0;
        public final int arg1;
        public final byte[] payload;

        public Packet(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload == null ? new byte[0] : payload;
        }
    }

    public enum Handshake { ONLINE, TLS_REQUIRED, NOT_APPROVED, REJECTED }

    public static final class ServiceResult {
        public final boolean opened;
        public final boolean timedOut;
        public final byte[] output;

        ServiceResult(boolean opened, boolean timedOut, byte[] output) {
            this.opened = opened;
            this.timedOut = timedOut;
            this.output = output;
        }

        public String text() { return new String(output, StandardCharsets.UTF_8); }
    }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int nextLocalId = 1;
    private String banner = "";

    private LocalAdbClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new DataInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
    }

    public static LocalAdbClient connect(String host, int port, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            return new LocalAdbClient(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    public String banner() { return banner; }

    // ── wire format ──

    public static byte[] encode(Packet p) {
        int sum = 0;
        for (byte b : p.payload) sum += b & 0xff;
        ByteBuffer buf = ByteBuffer.allocate(24 + p.payload.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(p.command).putInt(p.arg0).putInt(p.arg1);
        buf.putInt(p.payload.length).putInt(sum).putInt(~p.command);
        buf.put(p.payload);
        return buf.array();
    }

    /** Parses one 24-byte header; returns {command, arg0, arg1, length} or throws on a bad magic. */
    public static int[] decodeHeader(byte[] header) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = buf.getInt();
        int arg0 = buf.getInt();
        int arg1 = buf.getInt();
        int length = buf.getInt();
        buf.getInt(); // checksum: ignored, newer peers send zero
        int magic = buf.getInt();
        if (magic != ~command) throw new IOException("not an ADB packet (bad magic)");
        if (length < 0 || length > MAX_ACCEPTED_PAYLOAD) throw new IOException("ADB payload too large: " + length);
        return new int[] { command, arg0, arg1, length };
    }

    private void send(int command, int arg0, int arg1, byte[] payload) throws IOException {
        out.write(encode(new Packet(command, arg0, arg1, payload)));
        out.flush();
    }

    private Packet read(int timeoutMs) throws IOException {
        socket.setSoTimeout(Math.max(1, timeoutMs));
        byte[] header = new byte[24];
        in.readFully(header);
        int[] h = decodeHeader(header);
        byte[] payload = new byte[h[3]];
        in.readFully(payload);
        return new Packet(h[0], h[1], h[2], payload);
    }

    public static String commandName(int command) {
        switch (command) {
            case A_CNXN: return "CNXN";
            case A_AUTH: return "AUTH";
            case A_OPEN: return "OPEN";
            case A_OKAY: return "OKAY";
            case A_CLSE: return "CLSE";
            case A_WRTE: return "WRTE";
            case A_STLS: return "STLS";
            default: return String.format("0x%08x", command);
        }
    }

    // ── key handling ──

    /** Signs the device's 20-byte challenge the way adb does (RSA PKCS#1 v1.5, SHA-1 DigestInfo). */
    public static byte[] signToken(PrivateKey key, byte[] token) throws GeneralSecurityException {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(key);
        s.update(SHA1_DIGEST_INFO);
        s.update(token);
        return s.sign();
    }

    /** Encodes an RSA-2048 public key in adb's own format: base64(struct) + " name" + NUL. */
    public static byte[] encodePublicKey(RSAPublicKey key, String name) {
        BigInteger n = key.getModulus();
        if (n.bitLength() != KEY_BYTES * 8) throw new IllegalArgumentException("need an RSA-2048 key");
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32));
        BigInteger rr = BigInteger.ONE.shiftLeft(KEY_BYTES * 8 * 2).mod(n);
        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + KEY_BYTES + KEY_BYTES + 4).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(KEY_WORDS);
        buf.putInt(n0inv.intValue());
        buf.put(littleEndian(n));
        buf.put(littleEndian(rr));
        buf.putInt(key.getPublicExponent().intValue());
        String text = Base64.getEncoder().encodeToString(buf.array()) + " " + name;
        byte[] ascii = text.getBytes(StandardCharsets.US_ASCII);
        byte[] withNul = new byte[ascii.length + 1];
        System.arraycopy(ascii, 0, withNul, 0, ascii.length);
        return withNul;
    }

    private static byte[] littleEndian(BigInteger v) {
        byte[] be = v.toByteArray();
        byte[] le = new byte[KEY_BYTES];
        for (int i = 0; i < KEY_BYTES && i < be.length; i++) le[i] = be[be.length - 1 - i];
        return le;
    }

    // ── session ──

    /**
     * Runs the connect/auth exchange. If the unit does not know this key it shows its own
     * "Allow USB debugging?" prompt; approvalTimeoutMs is how long to wait for the tap.
     */
    public Handshake handshake(PrivateKey privateKey, RSAPublicKey publicKey, String keyName,
            int approvalTimeoutMs, Log log) throws IOException, GeneralSecurityException {
        send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.US_ASCII));
        boolean signed = false;
        boolean sentKey = false;
        int timeout = 5_000;
        while (true) {
            Packet p;
            try {
                p = read(timeout);
            } catch (SocketTimeoutException e) {
                if (sentKey) {
                    log.line("No approval within " + (approvalTimeoutMs / 1000) + " s.");
                    return Handshake.NOT_APPROVED;
                }
                log.line("No reply to " + (signed ? "signature" : "CNXN") + ".");
                return Handshake.REJECTED;
            }
            switch (p.command) {
                case A_CNXN:
                    banner = new String(p.payload, StandardCharsets.UTF_8).replace("\0", "");
                    log.line("CNXN from device: version=0x" + Integer.toHexString(p.arg0) + " banner=" + banner);
                    return Handshake.ONLINE;
                case A_STLS:
                    log.line("Device asks for TLS (STLS); this client only speaks the classic transport.");
                    return Handshake.TLS_REQUIRED;
                case A_AUTH:
                    if (p.arg0 != AUTH_TOKEN) {
                        log.line("Unexpected AUTH type " + p.arg0);
                        return Handshake.REJECTED;
                    }
                    if (!signed) {
                        log.line("AUTH challenge received (" + p.payload.length + " bytes); sending signature.");
                        send(A_AUTH, AUTH_SIGNATURE, 0, signToken(privateKey, p.payload));
                        signed = true;
                    } else if (!sentKey) {
                        log.line("Key not yet trusted; sending public key. Approve the prompt on the screen.");
                        send(A_AUTH, AUTH_RSAPUBLICKEY, 0, encodePublicKey(publicKey, keyName));
                        sentKey = true;
                        timeout = approvalTimeoutMs;
                    } else {
                        log.line("Device sent another challenge after the key (still waiting).");
                    }
                    break;
                default:
                    log.line("Unexpected " + commandName(p.command) + " during handshake.");
                    return Handshake.REJECTED;
            }
        }
    }

    /** Opens one ADB service (for example "shell:id") and collects its output until it closes. */
    public ServiceResult open(String service, int timeoutMs, int maxBytes) throws IOException {
        int localId = nextLocalId++;
        send(A_OPEN, localId, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream collected = new ByteArrayOutputStream();
        boolean opened = false;
        int remoteId = 0;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = deadline - System.currentTimeMillis();
            Packet p;
            try {
                if (left <= 0) throw new SocketTimeoutException();
                p = read((int) left);
            } catch (SocketTimeoutException e) {
                if (opened) send(A_CLSE, localId, remoteId, null);
                return new ServiceResult(opened, true, collected.toByteArray());
            }
            if (p.arg1 != localId && p.command != A_CLSE) continue; // stray packet for another stream
            switch (p.command) {
                case A_OKAY:
                    opened = true;
                    remoteId = p.arg0;
                    break;
                case A_WRTE:
                    opened = true;
                    remoteId = p.arg0;
                    if (collected.size() < maxBytes) {
                        collected.write(p.payload, 0, Math.min(p.payload.length, maxBytes - collected.size()));
                    }
                    send(A_OKAY, localId, remoteId, null);
                    break;
                case A_CLSE:
                    if (p.arg1 != localId) break;
                    if (opened) send(A_CLSE, localId, p.arg0, null);
                    return new ServiceResult(opened, false, collected.toByteArray());
                default:
                    break;
            }
        }
    }

    @Override
    public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
