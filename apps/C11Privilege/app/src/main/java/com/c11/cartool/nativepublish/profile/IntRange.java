package com.c11.cartool.nativepublish.profile;

/** 闭区间值对象；min/max 均为非负且 min <= max。 */
public final class IntRange {
    public final int min;
    public final int max;

    public IntRange(int min, int max) {
        if (min < 0) throw new IllegalArgumentException("range min 不能为负");
        if (max < min) throw new IllegalArgumentException("range max 不能小于 min");
        this.min = min;
        this.max = max;
    }

    public boolean contains(int value) { return value >= min && value <= max; }

    public boolean overlaps(IntRange other) {
        return other != null && min <= other.max && other.min <= max;
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof IntRange)) return false;
        IntRange that = (IntRange) o;
        return min == that.min && max == that.max;
    }

    @Override public int hashCode() {
        return 31 * min + max;
    }

    @Override public String toString() {
        return "[" + min + ".." + max + "]";
    }
}
