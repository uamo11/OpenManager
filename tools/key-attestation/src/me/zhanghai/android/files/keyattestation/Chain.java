package me.zhanghai.android.files.keyattestation;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The certificates that vouch for a key, from the one of the key to the root. */
final class Chain {
    enum Root { GOOGLE, SOFTWARE, SAMSUNG, UNKNOWN }

    /** SHA-256 of the public key of each known root (SubjectPublicKeyInfo). */
    private static final Map<String, Root> ROOTS = new HashMap<>();

    static {
        // https://android.googleapis.com/attestation/root: RSA, P-384 (2026) and ML-DSA.
        ROOTS.put("feb2ea7551ee316ed4bb443c8293b884dbfdea40b603ee3e4f4a897e4580fbae", Root.GOOGLE);
        ROOTS.put("3ee44512a1af2beb39c889490c60ea3f82e43f5d5a5532f5ab9419f676cd07ec", Root.GOOGLE);
        ROOTS.put("448683040b314116a2de8d318812da1d14ee2102a661859d8a8750ab1e4234c1", Root.GOOGLE);
        // Published with Android: anybody can sign with them.
        ROOTS.put("d5100c7942ef2e8310dc30ef82729680cf48d690735c3f68179a33c7c370f286", Root.SOFTWARE);
        ROOTS.put("f2c4746f545946c100e72297f8f946344d7052f03a2f694221f9c893b0e6f711", Root.SOFTWARE);
        ROOTS.put("b1ebc512fc4fa78f1b5485360a612c9bca058328831be8ce041181cfc6cc0927", Root.SAMSUNG);
        ROOTS.put("6b15a74d196a6453ecc359797e37e9f3385b6190f8ce7b28100aa881b96725d8", Root.SAMSUNG);
        ROOTS.put("a98d7466cdc535d4ec870837fe16e85f874a341ac257ce73913b0c987eaaa82d", Root.SAMSUNG);
    }

    static final class Link {
        X509Certificate certificate;
        boolean isSigned;
        boolean isExpired;
        /** Why Google revoked it, or null. */
        String revoked;

        /** The number that Google's list uses. */
        String serial() {
            return certificate.getSerialNumber().toString(16);
        }
    }

    final List<Link> links = new ArrayList<>();
    Root root = Root.UNKNOWN;
    Attestation attestation;
    /** Why there is none, if there is none. */
    String attestationError;
    /** The attestation is not in the certificate of the key: another key could have signed that one. */
    boolean isAttestationMisplaced;
    /** Its keys come from Google over the network and change, instead of being put in the factory. */
    boolean isRemote;

    boolean isSigned() {
        for (Link link : links) if (!link.isSigned) return false;
        return !links.isEmpty();
    }

    boolean isExpired() {
        for (Link link : links) if (link.isExpired) return true;
        return false;
    }

    boolean isRevoked() {
        for (Link link : links) if (link.revoked != null) return true;
        return false;
    }

    static Chain check(Certificate[] certificates, Revoked list, Date now) {
        Chain chain = new Chain();
        for (int i = 0; i < certificates.length; i++) {
            Link link = new Link();
            link.certificate = (X509Certificate) certificates[i];
            X509Certificate issuer = (X509Certificate) certificates[Math.min(i + 1, certificates.length - 1)];
            link.isSigned = isSignedBy(link.certificate, issuer);
            link.revoked = list.reasonOf(link.certificate.getSerialNumber());
            chain.links.add(link);
        }
        if (certificates.length == 0) return chain;
        Root known = ROOTS.get(hex(sha256(publicKey(chain.links.get(certificates.length - 1).certificate))));
        if (known != null) chain.root = known;
        // From the root: whoever has a key with a certificate can sign more below it.
        for (int i = certificates.length - 1; i >= 0 && chain.attestation == null && chain.attestationError == null; i--) {
            X509Certificate certificate = chain.links.get(i).certificate;
            if (certificate.getExtensionValue("1.3.6.1.4.1.11129.2.1.30") != null) chain.isRemote = true;
            byte[] extension = certificate.getExtensionValue(Attestation.OID);
            if (extension == null) continue;
            try {
                chain.attestation = Attestation.parse(extension);
                chain.isAttestationMisplaced = i != 0;
            } catch (RuntimeException e) {
                chain.attestationError = String.valueOf(e.getMessage());
            }
        }
        // As Google does: those put in the factory cannot be renewed, and the one of the key says any date.
        for (int i = 1; i < certificates.length; i++) {
            Link link = chain.links.get(i);
            link.isExpired = chain.isRemote && link.certificate.getNotAfter().before(now);
        }
        return chain;
    }

    private static boolean isSignedBy(X509Certificate certificate, X509Certificate issuer) {
        try {
            // Not their names: in Android 7 the key says "Android Keymaster" and it is not the name of the next one.
            certificate.verify(issuer.getPublicKey());
            return true;
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    /** Read here because Java does not know every kind of key. */
    static byte[] publicKey(X509Certificate certificate) {
        try {
            List<Der> fields = Der.of(certificate.getTBSCertificate()).expect(Der.SEQUENCE).children();
            // The version, [0], may not be there; before the key: serial, algorithm, issuer, dates and subject.
            return fields.get(fields.get(0).isContext ? 6 : 5).whole();
        } catch (GeneralSecurityException | RuntimeException e) {
            return new byte[0];
        }
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (byte value : data) text.append(Character.forDigit(value >> 4 & 15, 16)).append(Character.forDigit(value & 15, 16));
        return text.toString();
    }
}
