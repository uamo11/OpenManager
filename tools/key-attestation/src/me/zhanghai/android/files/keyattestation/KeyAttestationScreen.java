package me.zhanghai.android.files.keyattestation;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

import me.zhanghai.android.files.extensions.PluginScreen;

/**
 * Asks the phone for a new key and reads what its hardware certifies about it: whether the
 * bootloader is locked, where the keys are kept and who vouches for them. The key is deleted at once.
 * Nothing leaves the phone, and only the button that says so downloads something: Google's list.
 */
public final class KeyAttestationScreen implements PluginScreen {
    private static final String TAG = "OMAttestation";
    private static final int CONNECTION_TIMEOUT = 20_000;

    /** What was found, to show it again when the phone is turned. */
    private static final class Result {
        Report.Answer main;
        Report.Answer strongBox;
    }

    private static Result last;
    private Host host;
    private Locale locale;

    @Override
    public void open(Host host) {
        this.host = host;
        locale = host.activity().getResources().getConfiguration().getLocales().get(0);
        if (last != null) show(last, null);
        else check();
    }

    @Override
    public void close() {
        host = null;
    }

    private interface Work<T> {
        T run() throws Exception;
    }

    private interface Then<T> {
        void run(T value, Exception error);
    }

    private <T> void inBackground(Texts busy, Work<T> work, Then<T> then) {
        host.clear();
        host.busy(busy.in(locale));
        Activity activity = host.activity();
        new Thread(() -> {
            T value = null;
            Exception error = null;
            try {
                value = work.run();
            } catch (Exception e) {
                Log.w(TAG, e);
                error = e;
            }
            T done = value;
            Exception failure = error;
            activity.runOnUiThread(() -> {
                if (host != null) then.run(done, failure);
            });
        }, "om-attestation").start();
    }

    private void check() {
        Context context = host.activity().getApplicationContext();
        inBackground(Texts.CHECKING, () -> {
            Revoked list = list(context);
            Result result = new Result();
            result.main = ask(false, list);
            boolean hasStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE);
            result.strongBox = hasStrongBox ? ask(true, list) : null;
            return result;
        }, (result, error) -> show(result, error));
    }

    private static Report.Answer ask(boolean isStrongBox, Revoked list) {
        Report.Answer answer = new Report.Answer();
        // Its own for each check: two at once would delete each other's key.
        String alias = "om_key_attestation_" + UUID.randomUUID();
        KeyStore store = null;
        try {
            store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            byte[] challenge = new byte[32];
            new SecureRandom().nextBytes(challenge);
            KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(challenge);
            if (isStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) spec.setIsStrongBoxBacked(true);
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(spec.build());
            generator.generateKeyPair();
            Certificate[] certificates = store.getCertificateChain(alias);
            if (certificates == null || certificates.length == 0) throw new IOException("AndroidKeyStore: 0 certificates");
            answer.chain = Chain.check(certificates, list, new Date());
            Attestation attestation = answer.chain.attestation;
            answer.isChallengeRight = attestation == null || Arrays.equals(attestation.challenge, challenge);
            Log.i(TAG, "certificates=" + certificates.length + " root=" + answer.chain.root + " signed=" + answer.chain.isSigned() +
                    " level=" + (attestation == null ? answer.chain.attestationError : attestation.level + " locked=" + attestation.isLocked));
        } catch (Exception e) {
            Log.w(TAG, e);
            Throwable cause = e.getCause();
            answer.error = e + (cause == null ? "" : "\n" + cause);
        } finally {
            try {
                if (store != null) store.deleteEntry(alias);
            } catch (Exception e) {
                Log.w(TAG, e);
            }
        }
        return answer;
    }

    private void show(Result result, Exception error) {
        host.clear();
        if (result == null) {
            host.card(BAD, Texts.NO_KEY.in(locale), String.valueOf(error));
            host.buttons(new String[] { Texts.AGAIN.in(locale) }, new Runnable[] { this::check });
            return;
        }
        last = result;
        Revoked list = list(host.activity());
        Report report = new Report(result.main, result.strongBox, list, locale);
        boolean isFirst = true;
        for (Report.Item item : report.items) {
            if (item.rows != null) host.table(item.rows);
            else if (item.state == null) host.heading(item.title);
            else host.card(item.state, item.title, item.text);
            if (isFirst) {
                isFirst = false;
                host.buttons(
                        new String[] { Texts.SAVE.in(locale), Texts.UPDATE.in(locale), Texts.AGAIN.in(locale) },
                        new Runnable[] { () -> save(report, result), this::update, this::check });
            }
        }
        host.card(PLAIN, "", Texts.NOTE.in(locale));
    }

    private void save(Report report, Result result) {
        File folder = new File("/storage/emulated/0/OM2/key-attestation");
        File file = new File(folder, new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date()) + ".txt");
        try {
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException(folder.getPath());
            StringBuilder text = new StringBuilder(Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n\n")
                    .append(report.asText());
            for (Report.Answer answer : new Report.Answer[] { result.main, result.strongBox }) {
                if (answer == null || answer.chain == null) continue;
                text.append(answer == result.strongBox ? "\nStrongBox\n" : "\n");
                for (Chain.Link link : answer.chain.links) {
                    text.append("-----BEGIN CERTIFICATE-----\n")
                            .append(Base64.encodeToString(link.certificate.getEncoded(), Base64.DEFAULT))
                            .append("-----END CERTIFICATE-----\n");
                }
            }
            write(file, text.toString().getBytes("UTF-8"));
            host.show(file);
        } catch (Exception e) {
            Log.w(TAG, e);
            host.toast(String.valueOf(e.getMessage()));
        }
    }

    // region Google's list

    private static File listFile(Context context) {
        return new File(context.getFilesDir(), "key_attestation/status.json");
    }

    /** The one that was downloaded, if it is newer than the one inside. */
    private static Revoked list(Context context) {
        Revoked builtIn = Revoked.builtIn();
        File file = listFile(context);
        if (!file.isFile()) return builtIn;
        String date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(file.lastModified()));
        if (date.compareTo(builtIn.date) < 0) return builtIn;
        try (InputStream in = new FileInputStream(file)) {
            return Revoked.parse(new String(read(in), "UTF-8"), date);
        } catch (IOException e) {
            Log.w(TAG, e);
            return builtIn;
        }
    }

    private void update() {
        Context context = host.activity().getApplicationContext();
        inBackground(Texts.UPDATE, () -> {
            HttpURLConnection connection = (HttpURLConnection) new URL(Revoked.ADDRESS).openConnection();
            connection.setConnectTimeout(CONNECTION_TIMEOUT);
            connection.setReadTimeout(CONNECTION_TIMEOUT);
            byte[] json;
            try {
                if (connection.getResponseCode() != 200) throw new IOException("HTTP " + connection.getResponseCode());
                json = read(connection.getInputStream());
            } finally {
                connection.disconnect();
            }
            Revoked list = Revoked.parse(new String(json, "UTF-8"), "");
            File file = listFile(context);
            file.getParentFile().mkdirs();
            write(file, json);
            if (last != null) {
                for (Report.Answer answer : new Report.Answer[] { last.main, last.strongBox }) {
                    if (answer == null || answer.chain == null) continue;
                    for (Chain.Link link : answer.chain.links) link.revoked = list.reasonOf(link.certificate.getSerialNumber());
                }
            }
            return last;
        }, (result, error) -> {
            show(last, error);
            host.toast(error == null ? Texts.UPDATED.in(locale) : String.valueOf(error.getMessage()));
        });
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int count; (count = in.read(buffer)) > 0; ) {
            out.write(buffer, 0, count);
            // Today it is 187 KB.
            if (out.size() > 32 << 20) throw new IOException("Too long");
        }
        return out.toByteArray();
    }

    /** All of it or nothing. */
    private static void write(File file, byte[] data) throws IOException {
        File part = new File(file.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(data);
        }
        if (!part.renameTo(file)) throw new IOException(file.getPath());
    }

    // endregion
}
