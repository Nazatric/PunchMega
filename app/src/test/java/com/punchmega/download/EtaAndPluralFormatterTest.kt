package com.punchmega.download

import org.junit.Assert.assertEquals
import org.junit.Test

class EtaAndPluralFormatterTest {
    @Test fun formatsHumanEtaAndPluralCounts() {
        assertEquals("5m 35s", DownloadText.eta(335))
        assertEquals("1h 05m", DownloadText.eta(3900))
        assertEquals("1 item", DownloadText.count(1, "item"))
        assertEquals("2 items", DownloadText.count(2, "item"))
        assertEquals("1 file", DownloadText.count(1, "file"))
        assertEquals("Connection timed out — tap Resume to continue from 2.16 GB", DownloadText.friendlyError("SocketTimeoutException: timeout", 2_319_874_089L))
    }
}
