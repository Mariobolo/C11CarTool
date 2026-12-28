package com.c11.cartool.nativepublish.policy;

import com.c11.cartool.nativepublish.profile.Protocol;

import java.util.Objects;

/** 一次发布意图中的事件：id + 可选协议覆盖；protocol 为 null 表示继承全局 reliability。 */
public final class PolicyEvent {
    public final int id;
    public final Protocol protocol;

    public PolicyEvent(int id, Protocol protocol) {
        this.id = id;
        this.protocol = protocol;
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PolicyEvent)) return false;
        PolicyEvent that = (PolicyEvent) o;
        return id == that.id && protocol == that.protocol;
    }

    @Override public int hashCode() {
        return Objects.hash(Integer.valueOf(id), protocol);
    }

    @Override public String toString() {
        return "PolicyEvent{id=" + id + ", protocol=" + protocol + "}";
    }
}
