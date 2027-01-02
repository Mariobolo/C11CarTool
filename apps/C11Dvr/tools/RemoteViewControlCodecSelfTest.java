import com.c11.dvr.remote.RemoteViewControlCodec;
import com.c11.dvr.remote.RemoteViewControlCodec.Command;
import com.c11.dvr.remote.RemoteViewControlCodec.Type;
import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

public final class RemoteViewControlCodecSelfTest {
    private static int pass = 0, fail = 0;
    private interface ThrowingRunnable { void run() throws Exception; }
    private static void runCase(String name, ThrowingRunnable r) {
        try { r.run(); pass++; System.out.println("PASS " + name); }
        catch (Throwable t) { fail++; System.out.println("FAIL " + name + " (" + t + ")"); }
    }
    private static void check(boolean c, String m) { if (!c) throw new AssertionError(m); }
    private static void expectDecodeFail(String json) throws Exception {
        try { RemoteViewControlCodec.decode(json); }
        catch (ProtocolException expected) { return; }
        throw new AssertionError("should reject: " + json);
    }
    private static void expectIae(ThrowingRunnable r) throws Exception {
        try { r.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("expected IllegalArgumentException");
    }

    public static void main(String[] args) {
        runCase("encodeWatch canonical", () -> check("{\"type\":\"watch\",\"channel\":0,\"seq\":1}".equals(RemoteViewControlCodec.encodeWatch(0, 1)), "canonical watch"));
        runCase("encodeStop canonical", () -> check("{\"type\":\"stop\",\"seq\":2}".equals(RemoteViewControlCodec.encodeStop(2)), "canonical stop"));
        runCase("decode canonical watch", () -> {
            Command c = RemoteViewControlCodec.decode("{\"type\":\"watch\",\"channel\":2,\"seq\":7}");
            check(c.type == Type.WATCH && c.channel == 2 && c.seq == 7, "fields");
        });
        runCase("decode canonical stop", () -> {
            Command c = RemoteViewControlCodec.decode("{\"type\":\"stop\",\"seq\":8}");
            check(c.type == Type.STOP && c.channel == -1 && c.seq == 8, "fields");
        });
        runCase("watch roundtrip channel bounds 0 and 255", () -> {
            Command a = RemoteViewControlCodec.decode(RemoteViewControlCodec.encodeWatch(0, 1));
            Command b = RemoteViewControlCodec.decode(RemoteViewControlCodec.encodeWatch(255, Integer.MAX_VALUE));
            check(a.channel == 0 && a.seq == 1 && b.channel == 255 && b.seq == Integer.MAX_VALUE, "bounds roundtrip");
        });
        runCase("stop roundtrip max seq", () -> {
            Command c = RemoteViewControlCodec.decode(RemoteViewControlCodec.encodeStop(Integer.MAX_VALUE));
            check(c.type == Type.STOP && c.seq == Integer.MAX_VALUE, "max seq");
        });
        runCase("whitespace and arbitrary field order accepted", () -> {
            Command c = RemoteViewControlCodec.decode(" \r\n { \"seq\" : 3 , \"channel\" : 1 , \"type\" : \"watch\" } \t ");
            check(c.type == Type.WATCH && c.channel == 1 && c.seq == 3, "reordered watch");
            Command s = RemoteViewControlCodec.decode("{\"seq\":4,\"type\":\"stop\"}");
            check(s.type == Type.STOP && s.seq == 4, "reordered stop");
        });
        runCase("null and empty rejected", () -> { expectDecodeFail(null); expectDecodeFail(""); expectDecodeFail("   "); });
        runCase("message over 512 chars rejected", () -> {
            StringBuilder b = new StringBuilder("{\"type\":\"stop\",\"seq\":1}");
            while (b.length() <= RemoteViewControlCodec.MAX_MESSAGE_CHARS) b.append(' ');
            expectDecodeFail(b.toString());
        });
        runCase("empty object and non-object rejected", () -> { expectDecodeFail("{}"); expectDecodeFail("[]"); expectDecodeFail("null"); expectDecodeFail("\"watch\""); });
        runCase("unknown top-level/complex fields rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"x\":2}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"x\":{\"a\":1}}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":[1]}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":true}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":null}");
        });
        runCase("duplicate fields rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"seq\":2}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":0,\"channel\":1,\"seq\":1}");
            expectDecodeFail("{\"type\":\"stop\",\"type\":\"stop\",\"seq\":1}");
        });
        runCase("missing required fields rejected", () -> {
            expectDecodeFail("{\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":0}");
            expectDecodeFail("{\"type\":\"stop\"}");
            expectDecodeFail("{\"channel\":0,\"seq\":1}");
        });
        runCase("unsupported or wrong-typed type rejected", () -> {
            expectDecodeFail("{\"type\":\"start\",\"seq\":1}");
            expectDecodeFail("{\"type\":\"WATCH\",\"channel\":0,\"seq\":1}");
            expectDecodeFail("{\"type\":1,\"seq\":1}");
            expectDecodeFail("{\"type\":true,\"seq\":1}");
            expectDecodeFail("{\"type\":\"wa\\\\tch\",\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":0,\"seq\":1,\"\\u0074ype\":\"stop\"}");
        });
        runCase("stop with channel rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\",\"channel\":0,\"seq\":1}");
            expectDecodeFail("{\"type\":\"stop\",\"channel\":-1,\"seq\":1}");
        });
        runCase("seq non-positive rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\",\"seq\":0}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":0,\"seq\":0}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":-1}");
        });
        runCase("seq wrong types/format rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\",\"seq\":\"1\"}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1.0}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1e2}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":01}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":+1}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":2147483648}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":99999999999}");
        });
        runCase("channel negative/out-of-range/wrong types rejected", () -> {
            expectDecodeFail("{\"type\":\"watch\",\"channel\":-1,\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":256,\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":\"0\",\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":1.0,\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":true,\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":01,\"seq\":1}");
            expectDecodeFail("{\"type\":\"watch\",\"channel\":null,\"seq\":1}");
        });
        runCase("malformed separators/braces rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\" \"seq\":1}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1}}");
            expectDecodeFail("{\"type\":\"stop\",;\"seq\":1}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\" 1}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1x}");
        });
        runCase("trailing data rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1} x");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1}{}");
        });
        runCase("escaped/control/non-ASCII strings rejected", () -> {
            expectDecodeFail("{\"type\":\"stop\\n\",\"seq\":1}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"na\\u006de\":\"x\"}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"x\":\"a\\tb\"}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"x\":\"a\nb\"}");
            expectDecodeFail("{\"type\":\"stop\",\"seq\":1,\"x\":\"中文\"}");
        });
        runCase("overlong key/value string rejected", () -> {
            StringBuilder b = new StringBuilder("{\"type\":\"stop\",\"seq\":1,\"");
            for (int i = 0; i < 70; i++) b.append('a');
            b.append("\":1}");
            expectDecodeFail(b.toString());
        });
        runCase("non-string keys rejected", () -> expectDecodeFail("{type:\"stop\",\"seq\":1}"));
        runCase("encode invalid channel/seq rejected", () -> {
            expectIae(() -> RemoteViewControlCodec.encodeWatch(-1, 1));
            expectIae(() -> RemoteViewControlCodec.encodeWatch(256, 1));
            expectIae(() -> RemoteViewControlCodec.encodeWatch(0, 0));
            expectIae(() -> RemoteViewControlCodec.encodeWatch(0, -3));
            expectIae(() -> RemoteViewControlCodec.encodeStop(0));
            expectIae(() -> RemoteViewControlCodec.encodeStop(-1));
        });
        runCase("Command toString contains no raw payload trick", () -> {
            Command c = RemoteViewControlCodec.decode("{\"type\":\"watch\",\"channel\":1,\"seq\":9}");
            check(c.toString().contains("WATCH") && c.toString().contains("channel=1") && c.toString().contains("seq=9"), "toString");
        });
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail != 0) System.exit(1);
    }
}
