package me.zhanghai.android.files.filejob

import me.zhanghai.android.files.provider.common.toNetworkIOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

class FileJobCancellationTest {
    @Test
    fun onlyTheUserCancels() {
        assertTrue(FileJob.isCancellation(InterruptedIOException()))
        assertFalse(FileJob.isCancellation(SocketTimeoutException("Read timed out")))
        assertFalse(FileJob.isCancellation(IOException("disk full")))
        assertFalse(FileJob.isCancellation(OutOfMemoryError()))
    }

    @Test
    fun aSilentServerIsAnOrdinaryError() {
        val timeout = SocketTimeoutException("Read timed out")
        val error = timeout.toNetworkIOException()
        assertFalse(error is InterruptedIOException)
        assertSame(timeout, error.cause)
    }
}
