import com.c11.dvr.remote.RemoteWebSocketFrame;
import com.c11.dvr.remote.RemoteWebSocketFrame.Frame;
import com.c11.dvr.remote.RemoteWebSocketFrame.MessageAssembler;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class RemoteWebSocketFrameSelfTest {
    private static int pass = 0, fail = 0;

    private interface ThrowingRunnable { void run() throws Exception; }

    private static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }

    private static void throwsProtocol(String name, ThrowingRunnable r) {
        try { r.run(); fail++; System.out.println("FAIL " + name + " (no exception)"); }
        catch (ProtocolException e) { pass++; System.out.println("PASS " + name); }
        catch (Throwable t) { fail++; System.out.println("FAIL " + name + " (" + t + ")"); }
    }

    private static byte[] server(int fin, int opcode, byte[] payload) {
        int len = payload.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(((fin != 0 ? 0x80 : 0) | opcode));
        if (len <= 125) o.write(len);
        else if (len <= 0xFFFF) { o.write(126); o.write((len >>> 8) & 0xFF); o.write(len & 0xFF); }
        else {
            o.write(127);
            long l = len;
            for (int s = 56; s >= 0; s -= 8) o.write((int) ((l >>> s) & 0xFF));
        }
        o.write(payload, 0, len);
        return o.toByteArray();
    }

    private static Frame decode(byte[] raw, int max) throws Exception {
        return RemoteWebSocketFrame.decodeServer(new ByteArrayInputStream(raw), max);
    }

    public static void main(String[] args) {
        try {
            byte[] mask = {0x12, 0x34, 0x56, 0x78};
            byte[] data = "Hello".getBytes(StandardCharsets.UTF_8);

            byte[] enc = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, data, true, mask);
            ok("client frame header FIN+BINARY+masked+len5", (enc[0] & 0xFF) == 0x82 && (enc[1] & 0xFF) == 0x85);
            ok("client frame mask echoed", enc[2] == 0x12 && enc[3] == 0x34 && enc[4] == 0x56 && enc[5] == 0x78);
            byte[] unmasked = new byte[data.length];
            for (int i = 0; i < data.length; i++) unmasked[i] = (byte) (enc[6 + i] ^ mask[i & 3]);
            ok("client payload correctly masked", Arrays.equals(unmasked, data));
            ok("client payload differs on wire", !Arrays.equals(Arrays.copyOfRange(enc, 6, enc.length), data));

            byte[] encTxt = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_TEXT, data, true, mask);
            ok("text opcode preserved", (encTxt[0] & 0xFF) == 0x81);
            byte[] encFrag = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_TEXT, data, false, mask);
            ok("FIN=0 preserved for fragmented data frame", (encFrag[0] & 0xFF) == 0x01);
            ok("null payload treated as empty", RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_PING, null, true, mask).length == 6);

            byte[] p125 = new byte[125];
            byte[] p126 = new byte[126];
            byte[] e125 = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, p125, true, mask);
            byte[] e126 = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, p126, true, mask);
            ok("payload 125 uses 7-bit length", (e125[1] & 0xFF) == (0x80 | 125) && e125.length == 2 + 4 + 125);
            ok("payload 126 uses 16-bit length", (e126[1] & 0xFF) == (0x80 | 126) && e126[2] == 0 && e126[3] == 126 && e126.length == 4 + 4 + 126);
            byte[] p65536 = new byte[65536];
            byte[] e65536 = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, p65536, true, mask);
            ok("payload 65536 uses 64-bit length", (e65536[1] & 0xFF) == (0x80 | 127) && e65536[2] == 0 && e65536[6] == 0 && e65536[7] == 1 && e65536[8] == 0 && e65536[9] == 0 && e65536.length == 10 + 4 + 65536);
            byte[] e65535 = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, new byte[65535], true, mask);
            ok("payload 65535 uses 16-bit length", (e65535[1] & 0xFF) == (0x80 | 126) && (e65535[2] & 0xFF) == 0xFF && (e65535[3] & 0xFF) == 0xFF && e65535.length == 4 + 4 + 65535);

            byte[] r1 = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, data, true);
            byte[] r2 = RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, data, true);
            ok("random client masks set MASK bit", (r1[1] & 0x80) != 0 && (r2[1] & 0x80) != 0);
            ok("two random masks differ", !Arrays.equals(Arrays.copyOfRange(r1, 2, 6), Arrays.copyOfRange(r2, 2, 6)));

            Frame f = decode(server(1, RemoteWebSocketFrame.OP_BINARY, data), 1024);
            ok("server binary frame parsed", f != null && f.fin && f.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(f.payload, data));
            Frame empty = decode(server(1, RemoteWebSocketFrame.OP_PONG, new byte[0]), 1024);
            ok("empty pong frame parsed", empty != null && empty.payload.length == 0 && empty.opcode == RemoteWebSocketFrame.OP_PONG);
            Frame p125f = decode(server(1, RemoteWebSocketFrame.OP_BINARY, p125), 125);
            ok("server 125 payload accepted at limit", p125f.payload.length == 125);
            Frame p126f = decode(server(1, RemoteWebSocketFrame.OP_BINARY, p126), 126);
            ok("server 126 payload parsed", p126f.payload.length == 126);
            byte[] big = new byte[70000];
            for (int i = 0; i < big.length; i++) big[i] = (byte) i;
            Frame bigf = decode(server(1, RemoteWebSocketFrame.OP_BINARY, big), 70000);
            ok("server 65536+ payload parsed", bigf.payload.length == 70000 && bigf.payload[69999] == big[69999]);
            Frame close = decode(server(1, RemoteWebSocketFrame.OP_CLOSE, new byte[]{3, (byte) 0xE8}), 1024);
            ok("server close frame parsed", close.opcode == RemoteWebSocketFrame.OP_CLOSE && close.payload[0] == 3);
            ok("clean EOF before first byte returns null", RemoteWebSocketFrame.decodeServer(new ByteArrayInputStream(new byte[0]), 1024) == null);
            ok("server text frame recognised", decode(server(1, RemoteWebSocketFrame.OP_TEXT, data), 1024).opcode == RemoteWebSocketFrame.OP_TEXT);

            throwsProtocol("masked server frame rejected", () -> decode(new byte[]{(byte) 0x82, (byte) 0x85, 1, 2, 3, 4, 0, 0, 0, 0, 0}, 1024));
            throwsProtocol("RSV1 bit rejected", () -> decode(new byte[]{(byte) 0xC2, 0x00}, 1024));
            throwsProtocol("reserved opcode 0x3 rejected", () -> decode(new byte[]{(byte) 0x83, 0x00}, 1024));
            throwsProtocol("reserved opcode 0xB rejected", () -> decode(new byte[]{(byte) 0x8B, 0x00}, 1024));
            throwsProtocol("fragmented control frame rejected", () -> decode(new byte[]{(byte) 0x09, 0x00}, 1024));
            throwsProtocol("control frame with 126 payload rejected", () -> decode(new byte[]{(byte) 0x89, 0x7E, 0x00, 0x7E}, 1024));
            throwsProtocol("non-minimal 16-bit length rejected", () -> decode(new byte[]{(byte) 0x82, 0x7E, 0x00, 0x7D}, 1024));
            throwsProtocol("non-minimal 64-bit length rejected", () -> decode(new byte[]{(byte) 0x82, 0x7F, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF}, 1024));
            throwsProtocol("64-bit length MSB set rejected", () -> decode(new byte[]{(byte) 0x82, 0x7F, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0}, 1024));
            throwsProtocol("payload above limit rejected before allocation", () -> decode(new byte[]{(byte) 0x82, 0x7E, 0x04, 0x00}, 1023));

            try { decode(new byte[]{(byte) 0x82, 0x7E, 0x01, 0x00, 1}, 1024); fail++; System.out.println("FAIL truncated payload raises"); }
            catch (EOFException e) { pass++; System.out.println("PASS truncated payload raises EOF"); }
            catch (Throwable t) { fail++; System.out.println("FAIL truncated payload (" + t + ")"); }
            try { decode(new byte[]{(byte) 0x82}, 1024); fail++; System.out.println("FAIL truncated header raises"); }
            catch (EOFException e) { pass++; System.out.println("PASS truncated header raises EOF"); }
            catch (Throwable t) { fail++; System.out.println("FAIL truncated header (" + t + ")"); }

            throwsProtocol("client unknown opcode rejected", () -> RemoteWebSocketFrame.encodeClient(3, data, true, mask));
            throwsProtocol("client fragmented control frame rejected", () -> RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_PING, data, false, mask));
            throwsProtocol("client control frame >125 rejected", () -> RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_PING, p126, true, mask));
            throwsProtocol("client mask wrong length rejected", () -> RemoteWebSocketFrame.encodeClient(RemoteWebSocketFrame.OP_BINARY, data, true, new byte[3]));

            MessageAssembler a = new MessageAssembler(64);
            ok("assembler single FIN binary returns immediately", a.accept(new Frame(true, RemoteWebSocketFrame.OP_BINARY, data)) != null && !a.inProgress());
            ok("assembler first fragmented frame returns null", a.accept(new Frame(false, RemoteWebSocketFrame.OP_BINARY, new byte[]{1, 2})) == null && a.inProgress());
            ok("assembler control frame interleaved ignored", a.accept(new Frame(true, RemoteWebSocketFrame.OP_PING, new byte[0])) == null && a.inProgress());
            ok("assembler continuation non-FIN returns null", a.accept(new Frame(false, RemoteWebSocketFrame.OP_CONTINUATION, new byte[]{3, 4})) == null);
            Frame done = a.accept(new Frame(true, RemoteWebSocketFrame.OP_CONTINUATION, new byte[]{5}));
            ok("assembler completes with original opcode and payload", done != null && done.fin && done.opcode == RemoteWebSocketFrame.OP_BINARY && Arrays.equals(done.payload, new byte[]{1, 2, 3, 4, 5}) && !a.inProgress());
            ok("assembler empty FIN continuation completes", a.accept(new Frame(false, RemoteWebSocketFrame.OP_TEXT, new byte[]{9})) == null
                    && a.accept(new Frame(true, RemoteWebSocketFrame.OP_CONTINUATION, new byte[0])).payload.length == 1);
            Frame single = new Frame(true, RemoteWebSocketFrame.OP_BINARY, data);
            Frame copy = a.accept(single);
            ok("assembler single frame returns defensive copy", copy.payload != single.payload && Arrays.equals(copy.payload, data));
            throwsProtocol("assembler rejects continuation without start", () -> new MessageAssembler().accept(new Frame(true, RemoteWebSocketFrame.OP_CONTINUATION, data)));
            throwsProtocol("assembler rejects new data frame during fragmented message", () -> {
                MessageAssembler m = new MessageAssembler();
                m.accept(new Frame(false, RemoteWebSocketFrame.OP_BINARY, new byte[]{1}));
                m.accept(new Frame(true, RemoteWebSocketFrame.OP_BINARY, new byte[]{2}));
            });
            throwsProtocol("assembler rejects message over size limit", () -> {
                MessageAssembler m = new MessageAssembler(4);
                m.accept(new Frame(false, RemoteWebSocketFrame.OP_BINARY, new byte[]{1, 2, 3}));
                m.accept(new Frame(true, RemoteWebSocketFrame.OP_CONTINUATION, new byte[]{4, 5}));
            });
            throwsProtocol("assembler rejects single frame over size limit", () -> new MessageAssembler(4).accept(new Frame(true, RemoteWebSocketFrame.OP_BINARY, new byte[5])));
            MessageAssembler r = new MessageAssembler(8);
            try {
                r.accept(new Frame(false, RemoteWebSocketFrame.OP_BINARY, new byte[4]));
                r.accept(new Frame(true, RemoteWebSocketFrame.OP_CONTINUATION, new byte[8]));
            } catch (ProtocolException ignored) { }
            ok("assembler resets state after over-limit failure", !r.inProgress() && r.accept(new Frame(true, RemoteWebSocketFrame.OP_BINARY, new byte[]{7})) != null);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL unexpected " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
