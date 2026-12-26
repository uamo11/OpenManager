package me.zhanghai.android.files.keyattestation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import me.zhanghai.android.files.extensions.PluginScreen;

/** What a check found, in order: the same for the screen and for the file. */
final class Report {
    /** One key that was asked for: in the secure area, or in StrongBox. */
    static final class Answer {
        Chain chain;
        boolean isChallengeRight = true;
        /** Instead of the rest: what the phone said when it did not do it. */
        String error;
    }

    static final class Item {
        /** Null in a heading, whose text is its title, and in a table. */
        final Integer state;
        final String title;
        final String text;
        final String[] rows;

        private Item(Integer state, String title, String text, String[] rows) {
            this.state = state;
            this.title = title;
            this.text = text;
            this.rows = rows;
        }
    }

    final List<Item> items = new ArrayList<>();
    int state = PluginScreen.GOOD;
    private final Locale locale;
    private final Revoked list;

    /** [strongBox]: null when the phone has none. */
    Report(Answer main, Answer strongBox, Revoked list, Locale locale) {
        this.locale = locale;
        this.list = list;
        List<String> found = new ArrayList<>();
        if (main.error == null) {
            judge(main, found);
        } else {
            worsen(PluginScreen.BAD);
            found.add(text(Texts.NO_KEY) + ":\n" + main.error);
        }
        if (strongBox != null && strongBox.error == null) {
            List<String> ofStrongBox = new ArrayList<>();
            judge(strongBox, ofStrongBox);
            for (String problem : ofStrongBox) if (!found.contains(problem)) found.add(problem);
        }
        card(state, text(state == PluginScreen.GOOD ? Texts.PASSES : state == PluginScreen.WARNING ? Texts.LOOK : Texts.FAILS),
                found.isEmpty() ? text(Texts.ALL_GOOD) : join(found, "\n"));
        if (main.error == null) {
            boot(main.chain.attestation);
            level(main.chain.attestation, strongBox == null ? text(Texts.NO_STRONGBOX) : text(Texts.HAS_STRONGBOX));
            chain(main.chain);
            details(main.chain.attestation);
            certificates(main.chain, text(Texts.CHAIN));
        }
        if (strongBox != null) {
            heading("StrongBox");
            if (strongBox.error != null) {
                card(PluginScreen.WARNING, text(Texts.NO_KEY), strongBox.error);
            } else {
                level(strongBox.chain.attestation, null);
                chain(strongBox.chain);
                certificates(strongBox.chain, "StrongBox · " + text(Texts.CHAIN));
            }
        }
    }

    private String text(Texts text) {
        return text.in(locale);
    }

    private void worsen(int to) {
        state = Math.max(state, to);
    }

    private void add(List<String> found, int state, Texts problem) {
        worsen(state);
        found.add("• " + text(problem));
    }

    private void judge(Answer answer, List<String> found) {
        Chain chain = answer.chain;
        if (!chain.isSigned()) add(found, PluginScreen.BAD, Texts.CHAIN_BROKEN);
        if (!answer.isChallengeRight) add(found, PluginScreen.BAD, Texts.CHALLENGE_WRONG);
        if (chain.isAttestationMisplaced) add(found, PluginScreen.BAD, Texts.CHAIN_MISPLACED);
        if (chain.isRevoked()) add(found, PluginScreen.BAD, Texts.REVOKED);
        if (chain.root == Chain.Root.SOFTWARE) add(found, PluginScreen.BAD, Texts.CHAIN_SOFTWARE);
        if (chain.root == Chain.Root.UNKNOWN) add(found, PluginScreen.WARNING, Texts.CHAIN_UNKNOWN);
        if (chain.isExpired()) add(found, PluginScreen.WARNING, Texts.CHAIN_EXPIRED);
        Attestation attestation = chain.attestation;
        if (attestation == null) {
            add(found, PluginScreen.BAD, Texts.UNREADABLE);
            return;
        }
        if (attestation.level == Attestation.SOFTWARE) add(found, PluginScreen.WARNING, Texts.LEVEL_SOFTWARE);
        if (!attestation.hasRootOfTrust) return;
        if (!attestation.isLocked) {
            worsen(PluginScreen.WARNING);
            found.add("• " + text(Texts.BOOTLOADER) + ": " + text(Texts.UNLOCKED).toLowerCase(locale));
        }
        if (attestation.bootState != Attestation.VERIFIED) {
            add(found, attestation.bootState == Attestation.FAILED ? PluginScreen.BAD : PluginScreen.WARNING, bootText(attestation));
        }
    }

    private static Texts bootText(Attestation attestation) {
        switch (attestation.bootState) {
            case Attestation.VERIFIED: return Texts.BOOT_VERIFIED;
            case Attestation.SELF_SIGNED: return Texts.BOOT_OWN;
            case Attestation.UNVERIFIED: return Texts.BOOT_UNVERIFIED;
            default: return Texts.BOOT_FAILED;
        }
    }

    private void boot(Attestation attestation) {
        if (attestation == null || !attestation.hasRootOfTrust) {
            card(PluginScreen.PLAIN, text(Texts.BOOTLOADER), text(Texts.NOT_SAID));
            return;
        }
        boolean isGood = attestation.isLocked && attestation.bootState == Attestation.VERIFIED;
        card(isGood ? PluginScreen.GOOD : attestation.bootState == Attestation.FAILED ? PluginScreen.BAD : PluginScreen.WARNING,
                text(Texts.BOOTLOADER) + ": " + text(attestation.isLocked ? Texts.LOCKED : Texts.UNLOCKED), text(bootText(attestation)));
    }

    private void level(Attestation attestation, String more) {
        if (attestation == null) return;
        Texts name = attestation.level == Attestation.STRONGBOX ? Texts.LEVEL_STRONGBOX
                : attestation.level == Attestation.TEE ? Texts.LEVEL_TEE : Texts.LEVEL_SOFTWARE;
        card(attestation.level == Attestation.SOFTWARE ? PluginScreen.WARNING : PluginScreen.GOOD, text(Texts.SECURITY),
                text(name) + "\n" + attestation.keymasterText() + (more == null ? "" : "\n" + more));
    }

    private void chain(Chain chain) {
        Texts name;
        int state = PluginScreen.GOOD;
        if (!chain.isSigned()) {
            name = Texts.CHAIN_BROKEN;
            state = PluginScreen.BAD;
        } else if (chain.root == Chain.Root.GOOGLE) {
            name = Texts.CHAIN_GOOGLE;
        } else if (chain.root == Chain.Root.SAMSUNG) {
            name = Texts.CHAIN_SAMSUNG;
        } else if (chain.root == Chain.Root.SOFTWARE) {
            name = Texts.CHAIN_SOFTWARE;
            state = PluginScreen.BAD;
        } else {
            name = Texts.CHAIN_UNKNOWN;
            state = PluginScreen.WARNING;
        }
        String more = "";
        if (chain.isExpired()) {
            more = "\n" + text(Texts.CHAIN_EXPIRED);
            state = Math.max(state, PluginScreen.WARNING);
        }
        if (chain.root == Chain.Root.GOOGLE) more += "\n" + text(chain.isRemote ? Texts.KEYS_REMOTE : Texts.KEYS_FACTORY);
        card(state, text(Texts.CHAIN) + ": " + chain.links.size(), text(name) + more);
        card(chain.isRevoked() ? PluginScreen.BAD : PluginScreen.GOOD, text(Texts.REVOCATION),
                text(chain.isRevoked() ? Texts.REVOKED : Texts.NOT_REVOKED) + "\n" +
                        String.format(locale, text(Texts.LIST), list.date, String.valueOf(list.size())));
    }

    private void details(Attestation attestation) {
        if (attestation == null) return;
        List<String> rows = new ArrayList<>();
        row(rows, "Android", attestation.osVersionText());
        row(rows, text(Texts.PATCH_SYSTEM), Attestation.patchText(attestation.osPatch));
        row(rows, text(Texts.PATCH_VENDOR), Attestation.patchText(attestation.vendorPatch));
        row(rows, text(Texts.PATCH_BOOT), Attestation.patchText(attestation.bootPatch));
        if (attestation.bootKey != null) row(rows, text(Texts.BOOT_KEY), Chain.hex(attestation.bootKey));
        if (attestation.bootHash != null) row(rows, text(Texts.BOOT_HASH), Chain.hex(attestation.bootHash));
        if (rows.isEmpty()) return;
        heading(text(Texts.DETAILS));
        items.add(new Item(null, null, null, rows.toArray(new String[0])));
    }

    private static void row(List<String> rows, String name, String value) {
        if (!value.isEmpty()) rows.addAll(Arrays.asList(name, value));
    }

    private void certificates(Chain chain, String title) {
        heading(title);
        for (int i = 0; i < chain.links.size(); i++) {
            Chain.Link link = chain.links.get(i);
            boolean isBad = link.revoked != null || !link.isSigned;
            String name = i == 0 ? text(Texts.KEY_CERTIFICATE) : link.certificate.getSubjectX500Principal().getName();
            card(isBad ? PluginScreen.BAD : link.isExpired ? PluginScreen.WARNING : PluginScreen.PLAIN, i + 1 + ". " + name,
                    (link.revoked == null ? "" : text(Texts.REVOKED_MARK) + " (" + link.revoked + ")\n") +
                            text(Texts.SERIAL) + ": " + link.serial() + "\n" +
                            // The one of the key says anything.
                            (i == 0 ? "" : text(Texts.VALID) + ": " + day(link.certificate.getNotBefore()) + " – " + day(link.certificate.getNotAfter()) + "\n") +
                            link.certificate.getSigAlgName());
        }
    }

    private static String day(java.util.Date date) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date);
    }

    private void heading(String title) {
        items.add(new Item(null, title, null, null));
    }

    private void card(int state, String title, String text) {
        items.add(new Item(state, title, text, null));
    }

    private static String join(List<String> parts, String by) {
        StringBuilder text = new StringBuilder();
        for (String part : parts) text.append(text.length() == 0 ? "" : by).append(part);
        return text.toString();
    }

    /** For a file that somebody else will read. */
    String asText() {
        StringBuilder out = new StringBuilder();
        for (Item item : items) {
            if (item.rows != null) {
                for (int i = 0; i < item.rows.length; i += 2) out.append(item.rows[i]).append(": ").append(item.rows[i + 1]).append('\n');
                out.append('\n');
            } else if (item.state == null) {
                out.append("== ").append(item.title).append(" ==\n\n");
            } else {
                String mark = item.state == PluginScreen.GOOD ? "[OK] " : item.state == PluginScreen.WARNING ? "[!] " : item.state == PluginScreen.BAD ? "[X] " : "";
                out.append(mark).append(item.title).append('\n').append(item.text).append("\n\n");
            }
        }
        return out.append(text(Texts.NOTE)).append('\n').toString();
    }
}
