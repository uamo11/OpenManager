/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.root

import me.zhanghai.android.files.provider.root.CommandGuard.Existing
import me.zhanghai.android.files.provider.root.CommandGuard.Policy
import me.zhanghai.android.files.provider.root.CommandGuard.Privilege
import me.zhanghai.android.files.provider.root.CommandGuard.Reason
import me.zhanghai.android.files.provider.root.CommandGuard.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replacing or emptying an existing file loses its content like a deletion: the script's rule
 * (Block / Ask) applies to `cp /dev/null f`, `truncate -s 0 f`, `mv -f a f` and `dd of=f` too.
 */
class OverwritePolicyTest {

    private val music = "/storage/emulated/0/Music"
    private val files = setOf("$music/a.txt", "$music/b.txt", "$music/Album/a.txt")
    private val dirs = setOf(music, "$music/Album")

    private fun existing(path: String) = when (path) {
        in files -> Existing.FILE
        in dirs -> Existing.DIR
        else -> Existing.NONE
    }

    private fun decide(policy: Policy, privilege: Privilege, vararg argv: String) = CommandGuard.decide(
        CommandGuard.analyze(music, argv.toList(), existing = ::existing),
        policy, deadMan = true, dfroot = true, privilege = privilege
    )

    @Test
    fun blockRuleStopsEveryWayOfReplacingAFile() {
        for (privilege in Privilege.values()) {
            for (argv in listOf(
                arrayOf("cp", "/dev/null", "a.txt"),
                arrayOf("toybox", "cp", "/dev/null", "a.txt"),
                arrayOf("truncate", "-s", "0", "a.txt"),
                arrayOf("mv", "-f", "b.txt", "a.txt"),
                arrayOf("cp", "a.txt", "Album"),
                arrayOf("dd", "if=/dev/zero", "of=a.txt", "count=1"),
                arrayOf("ln", "-sf", "/dev/null", "a.txt"),
                arrayOf("rm", "a.txt"),
            )) {
                val d = decide(Policy.BLOCK, privilege, *argv)
                assertEquals("${privilege.name} ${argv.joinToString(" ")}", Verdict.BLOCK, d.verdict)
                assertEquals(Reason.POLICY_BLOCK, d.reason)
            }
        }
    }

    @Test
    fun askRuleAsksAndAllowRuleAllows() {
        assertEquals(Verdict.ASK, decide(Policy.ASK, Privilege.ROOT, "cp", "/dev/null", "a.txt").verdict)
        // Without root "Ask" only asks about massive deletions (as with rm).
        assertEquals(Verdict.ALLOW, decide(Policy.ASK, Privilege.USER, "cp", "/dev/null", "a.txt").verdict)
        for (privilege in Privilege.values()) {
            assertEquals(Verdict.ALLOW, decide(Policy.ALLOW, privilege, "truncate", "-s", "0", "a.txt").verdict)
        }
    }

    @Test
    fun copiesToNewNamesAreOrdinaryWork() {
        for (privilege in Privilege.values()) {
            for (argv in listOf(
                arrayOf("cp", "a.txt", "new.txt"),
                arrayOf("mv", "a.txt", "renamed.txt"),
                arrayOf("cp", "-n", "b.txt", "a.txt"),
                arrayOf("truncate", "-s", "0", "missing.txt"),
                arrayOf("dd", "if=/dev/zero", "of=a.txt", "conv=notrunc"),
            )) {
                val d = decide(Policy.BLOCK, privilege, *argv)
                assertEquals("${privilege.name} ${argv.joinToString(" ")}", Verdict.ALLOW, d.verdict)
            }
        }
        // Not "this script has deletions allowed": nothing was deleted.
        assertEquals(Reason.ORDINARY_CHANGE, decide(Policy.BLOCK, Privilege.ROOT, "cp", "a.txt", "new.txt").reason)
    }

    @Test
    fun withoutARuleOverwritesAreNotAskedAndSayWhy() {
        val d = decide(Policy.DEFAULT, Privilege.ROOT, "cp", "/dev/null", "a.txt")
        assertEquals(Verdict.ALLOW, d.verdict)
        assertEquals(Reason.NO_POLICY, d.reason)
        assertTrue(CommandGuard.analyze(music, listOf("cp", "/dev/null", "a.txt"), existing = ::existing).losesData)
    }

    @Test
    fun theOSIsStillProtectedFirst() {
        val d = decide(Policy.ALLOW, Privilege.ROOT, "cp", "/dev/null", "/system/build.prop")
        assertEquals(Verdict.BLOCK, d.verdict)
        assertEquals(Reason.DFROOT, d.reason)
    }
}
