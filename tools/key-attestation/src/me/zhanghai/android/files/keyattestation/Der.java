package me.zhanghai.android.files.keyattestation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** One element of ASN.1 in DER: what a certificate is written in. */
final class Der {
    static final int BOOLEAN = 0x01, INTEGER = 0x02, OCTETS = 0x04, ENUMERATED = 0x0A, SEQUENCE = 0x30;

    /** Class and number of the tag; for the long ones, only the number. */
    final int tag;
    final boolean isContext;
    private final byte[] data;
    private final int start;
    private final int from;
    private final int to;

    private Der(byte[] data, int start, int limit) {
        this.data = data;
        this.start = start;
        int at = start;
        int first = byteAt(at++, limit);
        isContext = (first & 0xC0) == 0x80;
        int number = first & 0x1F;
        if (number == 0x1F) {
            number = 0;
            int part;
            do {
                part = byteAt(at++, limit);
                if (number > 0xFFFFFF) throw new IllegalArgumentException("Tag too long");
                number = number << 7 | part & 0x7F;
            } while ((part & 0x80) != 0);
        }
        tag = isContext ? number : first;
        int length = byteAt(at++, limit);
        if (length > 0x7F) {
            int count = length & 0x7F;
            if (count == 0 || count > 4) throw new IllegalArgumentException("Length not allowed");
            length = 0;
            while (count-- > 0) length = length << 8 | byteAt(at++, limit);
        }
        if (length < 0 || length > limit - at) throw new IllegalArgumentException("It is cut");
        from = at;
        to = at + length;
    }

    static Der of(byte[] data) {
        return new Der(data, 0, data.length);
    }

    private int byteAt(int index, int limit) {
        if (index >= limit) throw new IllegalArgumentException("It is cut");
        return data[index] & 0xFF;
    }

    List<Der> children() {
        List<Der> result = new ArrayList<>();
        for (int at = from; at < to; ) {
            Der child = new Der(data, at, to);
            result.add(child);
            at = child.to;
        }
        return result;
    }

    /** What an element with an explicit tag has inside. */
    Der inside() {
        return new Der(data, from, to);
    }

    byte[] value() {
        return Arrays.copyOfRange(data, from, to);
    }

    /** With its tag and length. */
    byte[] whole() {
        return Arrays.copyOfRange(data, start, to);
    }

    Der expect(int expected) {
        if (isContext || tag != expected) throw new IllegalArgumentException("Tag " + tag + " instead of " + expected);
        return this;
    }

    long number() {
        if (to - from > 8 || to == from) throw new IllegalArgumentException("Number too long");
        long result = data[from];
        for (int i = from + 1; i < to; i++) result = result << 8 | data[i] & 0xFF;
        return result;
    }

    boolean isTrue() {
        return expect(BOOLEAN).number() != 0;
    }
}
