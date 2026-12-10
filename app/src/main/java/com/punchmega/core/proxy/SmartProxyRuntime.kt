package com.punchmega.core.proxy

import com.punchmega.core.mega.MegaHttp

/** Process-wide proxy pool shared by Settings, Explore, and the foreground transfer service. */
object SmartProxyRuntime {
    val manager = SmartProxyManager(baseClient = MegaHttp.client)
}
