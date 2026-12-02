/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToastCleanTest {

    private val smali = """
        .method public a()V
            .registers 3
            invoke-virtual {v0}, Landroid/widget/Toast;->show()V
            invoke-virtual {v1}, Landroidx/appcompat/app/AlertDialog${'$'}Builder;->show()Landroidx/appcompat/app/AlertDialog;
            move-result-object v2
            invoke-virtual {v1}, Landroid/app/Dialog;->show()V
            return-void
        .end method
    """.trimIndent()

    @Test
    fun neutralizesToastsAndDialogsInOnePass() {
        val (out, toasts, dialogs) = ToastDialogInjectorEngine.neutralize(
            smali, ToastDialogInjectorEngine.CleanOptions(cleanToasts = true, cleanDialogs = true)
        )
        assertEquals(1, toasts)
        assertEquals(2, dialogs)
        assertFalse(out.contains("Toast;->show"))
        assertFalse(out.contains("->show("))
        // The builder's result register still gets a value, so later code keeps verifying.
        assertTrue(out.contains("const/4 v2, 0x0"))
    }

    @Test
    fun onlyToastsWhenDialogsAreKept() {
        val (out, toasts, dialogs) = ToastDialogInjectorEngine.neutralize(
            smali, ToastDialogInjectorEngine.CleanOptions(cleanToasts = true, cleanDialogs = false)
        )
        assertEquals(1, toasts)
        assertEquals(0, dialogs)
        assertTrue(out.contains("Landroid/app/Dialog;->show()V"))
    }
}
