package dev.lattice.edge.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

/** #266 item 6: a download that fails on the network names its cause. */
class ModelDownloadWorkerErrorTest {
    @Test fun the_network_error_names_its_cause() {
        val text = ModelDownloadWorker.networkError(UnknownHostException("huggingface.co"))
        assertTrue(text, text.contains("huggingface.co"))
        assertTrue(text, !text.contains("unknown"))
    }

    @Test fun an_exception_without_a_message_is_named_by_its_type() {
        assertEquals(
            "Network error (SocketTimeoutException). Check the connection and try again.",
            ModelDownloadWorker.networkError(java.net.SocketTimeoutException()),
        )
    }
}
