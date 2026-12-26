package me.zhanghai.android.files.keyattestation;

import java.util.List;

/**
 * What the hardware of the phone says of itself in the certificate of a key, in the extension
 * 1.3.6.1.4.1.11129.2.1.17: https://source.android.com/docs/security/features/keystore/attestation
 */
final class Attestation {
    static final String OID = "1.3.6.1.4.1.11129.2.1.17";
    static final int SOFTWARE = 0, TEE = 1, STRONGBOX = 2;
    static final int VERIFIED = 0, SELF_SIGNED = 1, UNVERIFIED = 2, FAILED = 3;

    long version;
    int level;
    long keymasterVersion;
    int keymasterLevel;
    byte[] challenge;
    /** Whether what follows was said by the hardware. */
    boolean hasRootOfTrust;
    boolean isRootOfTrustOfHardware;
    byte[] bootKey;
    byte[] bootHash;
    boolean isLocked;
    int bootState;
    /** 0: not known. */
    long osVersion, osPatch, vendorPatch, bootPatch;

    /** [extension]: as X509Certificate.getExtensionValue gives it, inside an OCTET STRING. */
    static Attestation parse(byte[] extension) {
        List<Der> fields = Der.of(Der.of(extension).expect(Der.OCTETS).value()).expect(Der.SEQUENCE).children();
        if (fields.size() < 8) throw new IllegalArgumentException(fields.size() + " fields");
        Attestation result = new Attestation();
        result.version = fields.get(0).expect(Der.INTEGER).number();
        result.level = (int) fields.get(1).expect(Der.ENUMERATED).number();
        result.keymasterVersion = fields.get(2).expect(Der.INTEGER).number();
        result.keymasterLevel = (int) fields.get(3).expect(Der.ENUMERATED).number();
        result.challenge = fields.get(4).expect(Der.OCTETS).value();
        // In this order: what the hardware says takes the place of what Android says.
        result.read(fields.get(6).expect(Der.SEQUENCE), false);
        result.read(fields.get(7).expect(Der.SEQUENCE), true);
        return result;
    }

    private void read(Der list, boolean isHardware) {
        for (Der entry : list.children()) {
            if (!entry.isContext) continue;
            switch (entry.tag) {
                case 704:
                    List<Der> root = entry.inside().expect(Der.SEQUENCE).children();
                    bootKey = root.get(0).expect(Der.OCTETS).value();
                    isLocked = root.get(1).isTrue();
                    bootState = (int) root.get(2).expect(Der.ENUMERATED).number();
                    bootHash = root.size() > 3 ? root.get(3).expect(Der.OCTETS).value() : null;
                    hasRootOfTrust = true;
                    isRootOfTrustOfHardware = isHardware && level != SOFTWARE;
                    break;
                case 705: osVersion = entry.inside().number(); break;
                case 706: osPatch = entry.inside().number(); break;
                case 718: vendorPatch = entry.inside().number(); break;
                case 719: bootPatch = entry.inside().number(); break;
                default:
            }
        }
    }

    /** 160000 is 16, 80100 is 8.1.0. */
    String osVersionText() {
        if (osVersion <= 0) return "";
        long major = osVersion / 10000, minor = osVersion / 100 % 100, patch = osVersion % 100;
        return minor == 0 && patch == 0 ? String.valueOf(major) : major + "." + minor + "." + patch;
    }

    /** 202612 or 20261205, as 2026-12 or 2026-12-05. */
    static String patchText(long patch) {
        String text = String.valueOf(patch);
        if (text.length() != 6 && text.length() != 8) return patch <= 0 ? "" : text;
        return text.substring(0, 4) + "-" + text.substring(4, 6) + (text.length() == 8 ? "-" + text.substring(6) : "");
    }

    /** Keymaster 4.1 is 41 and KeyMint 1, 100. */
    String keymasterText() {
        return keymasterVersion >= 100 ? "KeyMint " + fraction(keymasterVersion, 100)
                : "Keymaster " + (keymasterVersion > 10 ? fraction(keymasterVersion, 10) : String.valueOf(keymasterVersion));
    }

    private static String fraction(long value, int unit) {
        return value % unit == 0 ? String.valueOf(value / unit) : value / unit + "." + value % unit;
    }
}
