package me.zhanghai.android.files.keyattestation;

import java.io.IOException;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The keys that Google no longer trusts, most of them because somebody published them:
 * https://android.googleapis.com/attestation/status. One comes inside, for a phone without a connection.
 */
final class Revoked {
    static final String ADDRESS = "https://android.googleapis.com/attestation/status";
    private static final Pattern ENTRY = Pattern.compile("\"([0-9a-fA-F]{1,64})\"\\s*:\\s*\\{([^{}]*)\\}");
    private static final Pattern FIELD = Pattern.compile("\"(status|reason)\"\\s*:\\s*\"([A-Z_]{1,40})\"");

    /** The day it was read, as 2026-12-26. */
    final String date;
    private final Map<String, String> reasons;

    private Revoked(String date, Map<String, String> reasons) {
        this.date = date;
        this.reasons = reasons;
    }

    int size() {
        return reasons.size();
    }

    static Revoked builtIn() {
        Map<String, String> reasons = new HashMap<>(4096);
        String reason = "";
        for (String part : RevokedData.SERIALS) {
            for (String word : part.split(" ")) {
                if (word.startsWith("=")) reason = word.substring(1);
                else reasons.put(new BigInteger(word, 36).toString(16), reason);
            }
        }
        return new Revoked(RevokedData.DATE, reasons);
    }

    static Revoked parse(String json, String date) throws IOException {
        if (!json.contains("\"entries\"")) throw new IOException("Google did not answer with its list");
        Map<String, String> reasons = new HashMap<>(4096);
        Matcher entry = ENTRY.matcher(json);
        while (entry.find()) {
            String status = "", reason = "";
            Matcher field = FIELD.matcher(entry.group(2));
            while (field.find()) {
                if (field.group(1).equals("status")) status = field.group(2);
                else reason = field.group(2);
            }
            reasons.put(key(entry.group(1)), reason.isEmpty() ? status : reason);
        }
        // It only grows: one that is much shorter was cut on the way.
        if (reasons.size() < RevokedData.COUNT / 2) throw new IOException("Only " + reasons.size() + " keys in the list of Google");
        return new Revoked(date, reasons);
    }

    /** Google writes the long numbers in hexadecimal and those of 64 bits, the older ones, in decimal. */
    static String key(String serial) {
        return serial.matches("[0-9]{17,20}") ? new BigInteger(serial).toString(16) : new BigInteger(serial, 16).toString(16);
    }

    String reasonOf(BigInteger serial) {
        return reasons.get(serial.toString(16));
    }
}
