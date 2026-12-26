package me.zhanghai.android.files.keyattestation;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.math.BigInteger;
import java.nio.file.Files;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** With the chains of real phones that Google publishes: the folder testdata of github.com/android/keyattestation. */
public final class ChainTest {
    private static int failures;

    private static void check(boolean isRight, String what) {
        if (isRight) return;
        failures++;
        System.out.println("FAIL  " + what);
    }

    private static Certificate[] read(File file) throws Exception {
        return CertificateFactory.getInstance("X.509")
                .generateCertificates(new ByteArrayInputStream(Files.readAllBytes(file.toPath()))).toArray(new Certificate[0]);
    }

    private static String field(String json, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"?([^\",}\\s]*)").matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static void find(File folder, List<File> into) {
        File[] files = folder.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File file : files) {
            if (file.isDirectory()) find(file, into);
            else if (file.getName().endsWith(".pem")) into.add(file);
        }
    }

    private static Report report(Chain chain, Revoked list) {
        Report.Answer answer = new Report.Answer();
        answer.chain = chain;
        return new Report(answer, null, list, Locale.ENGLISH);
    }

    public static void main(String[] arguments) throws Exception {
        for (Texts text : Texts.values()) {
            check(text.count() == 7, text + " is not in the seven languages");
            for (String language : new String[] { "en", "es", "zh", "ru", "pt", "in", "vi" }) {
                check(text.in(new Locale(language)).contains("%1$s") == text.in(Locale.ENGLISH).contains("%1$s"), text + " in " + language);
            }
        }
        Revoked list = Revoked.builtIn();
        check(list.size() == RevokedData.COUNT, "the list has " + list.size());
        List<File> files = new ArrayList<>();
        find(new File(arguments[0]), files);
        int compared = 0;
        Date now = new Date();
        for (File file : files) {
            File expected = new File(file.getPath().replaceAll("\\.pem$", ".json"));
            if (!expected.isFile() || file.getPath().contains("invalid")) continue;
            String name = file.getPath().substring(arguments[0].length()), json = new String(Files.readAllBytes(expected.toPath()), "UTF-8");
            Chain chain = Chain.check(read(file), list, now);
            Attestation attestation = chain.attestation;
            check(attestation != null, name + ": " + chain.attestationError);
            if (attestation == null) continue;
            check(chain.isSigned(), name + ": the signatures");
            check(!chain.isAttestationMisplaced, name + ": the place");
            check(chain.root != Chain.Root.UNKNOWN, name + ": the root");
            String level = attestation.level == 2 ? "STRONG_BOX" : attestation.level == 1 ? "TRUSTED_ENVIRONMENT" : "SOFTWARE";
            check(level.equals(field(json, "attestationSecurityLevel")), name + ": " + level);
            check(String.valueOf(attestation.version).equals(field(json, "attestationVersion")), name + ": version " + attestation.version);
            String locked = field(json, "deviceLocked"), state = field(json, "verifiedBootState"), patch = field(json, "osPatchLevel");
            if (locked != null) check(locked.equals(String.valueOf(attestation.isLocked)), name + ": locked " + attestation.isLocked);
            if (state != null) {
                check(state.equals(new String[] { "VERIFIED", "SELF_SIGNED", "UNVERIFIED", "FAILED" }[attestation.bootState]), name + ": boot " + attestation.bootState);
            }
            if (patch != null) check(patch.equals(String.valueOf(attestation.osPatch)), name + ": patch " + attestation.osPatch);
            check(!report(chain, list).asText().contains("null"), name + ": the report");
            compared++;
        }
        check(compared > 20, "only " + compared + " chains");

        // A good one, and then each of the things that can be wrong with it.
        Certificate[] good = read(new File(arguments[0], "tokay/sdk37/TEE_MLDSA_FACTORY.pem"));
        String serial = ((X509Certificate) good[1]).getSerialNumber().toString(16);
        StringBuilder many = new StringBuilder("{\"entries\": {");
        for (int i = 0; i < RevokedData.COUNT; i++) many.append('"').append(Integer.toHexString(i + 1)).append("\": {\"status\": \"REVOKED\"}, ");
        Revoked withIt = Revoked.parse(many + "\"" + serial + "\": {\"status\": \"REVOKED\", \"reason\": \"KEY_COMPROMISE\"}}}", "2026-01-01");
        check(!Chain.check(good, list, now).isRevoked(), "revoked and it is not");
        Chain revoked = Chain.check(good, withIt, now);
        check(revoked.isRevoked() && report(revoked, withIt).state == 3, "a revoked key");
        check(report(revoked, withIt).asText().contains("REVOKED (KEY_COMPROMISE)"), "the reason");
        check(Revoked.key("6681152659205225093").equals(new BigInteger("6681152659205225093").toString(16)), "a number in decimal");
        check(Revoked.key("0cc1a391fa2d595cd36f20144f03666c").equals("cc1a391fa2d595cd36f20144f03666c"), "a number in hexadecimal");
        try {
            Revoked.parse("{\"entries\": {}}", "2026-01-01");
            check(false, "an empty list");
        } catch (java.io.IOException e) {
            check(e.getMessage().contains("Only 0"), "an empty list: " + e.getMessage());
        }
        Certificate[] other = read(new File(arguments[0], "akita/sdk34/TEE_EC_NONE.pem"));
        Certificate[] mixed = good.clone();
        mixed[0] = other[0];
        check(!Chain.check(mixed, list, now).isSigned() && report(Chain.check(mixed, list, now), list).state == 3, "a chain of two phones");
        // A key with its attestation signing another certificate below it.
        Certificate[] longer = new Certificate[good.length + 1];
        System.arraycopy(good, 0, longer, 1, good.length);
        longer[0] = good[1];
        check(Chain.check(longer, list, now).isAttestationMisplaced, "an attestation that is not of the key");
        check(Chain.check(read(new File(arguments[1])), list, now).links.get(0).isSigned, "a key of Android 7");
        System.out.println(compared + " chains compared, " + failures + " failures");
        System.exit(failures == 0 ? 0 : 1);
    }
}
