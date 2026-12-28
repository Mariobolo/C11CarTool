package com.c11.cartool.nativepublish.profile;

/** SOME/IP 发布传输协议；JSON 使用小写 wireName（udp/tcp/both）。 */
public enum Protocol {
    UDP("udp"),
    TCP("tcp"),
    BOTH("both");

    private final String wireName;

    Protocol(String wireName) { this.wireName = wireName; }

    public String wireName() { return wireName; }

    public static Protocol fromWire(String value) {
        if (value == null) throw new IllegalArgumentException("protocol 不能为空");
        for (Protocol p : values()) {
            if (p.wireName.equals(value)) return p;
        }
        throw new IllegalArgumentException("未知 protocol（仅允许 udp/tcp/both）");
    }
}
