package com.c11.dvr.remote;

import com.c11.dvr.remote.RemoteWebSocketFrame.ProtocolException;

/**
 * [0.1.0-rc.29 远程查看准备] 远程查看最小控制命令编解码（纯 Java，无网络/Android 依赖）。
 *
 * <p>仅定义两种文本控制消息，供未来中转/网页端与 {@link RemoteViewSession} 之间的边界使用：</p>
 * <ul>
 *   <li>{@code {"type":"watch","channel":0,"seq":1}}</li>
 *   <li>{@code {"type":"stop","seq":2}}</li>
 * </ul>
 *
 * <p>为防止解析歧义/资源滥用，解码是严格白名单 JSON 子集：不接受嵌套对象/数组/布尔/null/小数/指数/转义；
 * 字符串仅可打印 ASCII；整数必须为无前导零的非负十进制且不超过 Integer.MAX_VALUE；未知字段、重复字段、
 * 缺失字段、watch 缺 channel/seq、stop 带 channel、尾随数据、超过 512 字符均拒绝。
 * 通道范围在 codec 只做 0..255 粗校验，实际白名单由 {@link RemoteViewSession} 决定；seq 必须 >=1。
 * 非法输入只抛通用错误信息，不回显/记录原始载荷。编码输出规范形式（固定字段顺序、无多余空白）。</p>
 *
 * <p>边界：仅命令语法层，不含鉴权/重放窗口外的排序策略/业务路由；未接入真实服务器或相机控制。</p>
 */
public final class RemoteViewControlCodec {
    public static final int MAX_MESSAGE_CHARS = 512;
    public static final int MAX_CHANNEL = 255;

    public enum Type { WATCH, STOP }

    public static final class Command {
        public final Type type;
        public final int channel;
        public final int seq;

        private Command(Type type, int channel, int seq) {
            this.type = type;
            this.channel = channel;
            this.seq = seq;
        }

        @Override public String toString() {
            return type == Type.WATCH
                    ? "Command{WATCH, channel=" + channel + ", seq=" + seq + "}"
                    : "Command{STOP, seq=" + seq + "}";
        }
    }

    private RemoteViewControlCodec() { }

    public static String encodeWatch(int channel, int seq) {
        if (channel < 0 || channel > MAX_CHANNEL) throw new IllegalArgumentException("channel out of range");
        requireSeq(seq);
        return "{\"type\":\"watch\",\"channel\":" + channel + ",\"seq\":" + seq + "}";
    }

    public static String encodeStop(int seq) {
        requireSeq(seq);
        return "{\"type\":\"stop\",\"seq\":" + seq + "}";
    }

    private static void requireSeq(int seq) {
        if (seq < 1) throw new IllegalArgumentException("seq must be >= 1");
    }

    private static final class Parser {
        final String s;
        int i = 0;
        Parser(String s) { this.s = s; }
        boolean eof() { return i >= s.length(); }
        char peek() throws ProtocolException {
            if (eof()) throw new ProtocolException("unexpected end of control message");
            return s.charAt(i);
        }
        char next() throws ProtocolException {
            if (eof()) throw new ProtocolException("unexpected end of control message");
            return s.charAt(i++);
        }
        void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') i++;
                else break;
            }
        }
        void expect(char want) throws ProtocolException {
            if (next() != want) throw new ProtocolException("malformed control message");
        }
        boolean startsInteger() throws ProtocolException {
            return peek() >= '0' && peek() <= '9';
        }
        String parseString() throws ProtocolException {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') break;
                if (c < 0x20 || c > 0x7E || c == '\\') throw new ProtocolException("invalid string in control message");
                if (b.length() >= 64) throw new ProtocolException("string too long in control message");
                b.append(c);
            }
            return b.toString();
        }
        int parseNonNegativeInt() throws ProtocolException {
            long v = 0;
            int digits = 0;
            while (!eof()) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') break;
                if (digits == 0 && c == '0' && i + 1 < s.length()) {
                    char n = s.charAt(i + 1);
                    if (n >= '0' && n <= '9') throw new ProtocolException("leading zero in number");
                }
                v = v * 10L + (c - '0');
                digits++;
                i++;
                if (digits > 10 || v > Integer.MAX_VALUE) throw new ProtocolException("number out of range");
            }
            if (digits == 0) throw new ProtocolException("integer expected");
            return (int) v;
        }
    }

    /** 严格解码控制消息；任何非法输入抛通用 {@link ProtocolException}，不回显原始内容。 */
    public static Command decode(String json) throws ProtocolException {
        if (json == null) throw new ProtocolException("control message required");
        if (json.isEmpty()) throw new ProtocolException("control message required");
        if (json.length() > MAX_MESSAGE_CHARS) throw new ProtocolException("control message too large");
        Parser p = new Parser(json);
        p.skipWs();
        p.expect('{');
        p.skipWs();
        if (p.peek() == '}') throw new ProtocolException("empty control object");
        boolean haveType = false, haveChannel = false, haveSeq = false;
        Type type = null;
        int channel = -1, seq = -1;
        while (true) {
            p.skipWs();
            String key = p.parseString();
            p.skipWs();
            p.expect(':');
            p.skipWs();
            if ("type".equals(key)) {
                if (haveType) throw new ProtocolException("duplicate field");
                String v = p.parseString();
                if ("watch".equals(v)) type = Type.WATCH;
                else if ("stop".equals(v)) type = Type.STOP;
                else throw new ProtocolException("unsupported control type");
                haveType = true;
            } else if ("channel".equals(key)) {
                if (haveChannel) throw new ProtocolException("duplicate field");
                if (!p.startsInteger()) throw new ProtocolException("channel must be non-negative integer");
                channel = p.parseNonNegativeInt();
                if (channel > MAX_CHANNEL) throw new ProtocolException("channel out of range");
                haveChannel = true;
            } else if ("seq".equals(key)) {
                if (haveSeq) throw new ProtocolException("duplicate field");
                if (!p.startsInteger()) throw new ProtocolException("seq must be positive integer");
                seq = p.parseNonNegativeInt();
                haveSeq = true;
            } else {
                throw new ProtocolException("unknown control field");
            }
            p.skipWs();
            char c = p.next();
            if (c == '}') break;
            if (c != ',') throw new ProtocolException("malformed control message");
            p.skipWs();
            if (p.peek() == '}') throw new ProtocolException("trailing comma in control message");
        }
        p.skipWs();
        if (!p.eof()) throw new ProtocolException("trailing data after control message");
        if (!haveType) throw new ProtocolException("missing type");
        if (type == Type.WATCH) {
            if (!haveChannel || !haveSeq) throw new ProtocolException("watch requires channel and seq");
            requireSeqProtocol(seq);
            return new Command(type, channel, seq);
        }
        if (haveChannel) throw new ProtocolException("stop must not include channel");
        if (!haveSeq) throw new ProtocolException("stop requires seq");
        requireSeqProtocol(seq);
        return new Command(type, -1, seq);
    }

    private static void requireSeqProtocol(int seq) throws ProtocolException {
        if (seq < 1) throw new ProtocolException("seq must be >= 1");
    }
}
