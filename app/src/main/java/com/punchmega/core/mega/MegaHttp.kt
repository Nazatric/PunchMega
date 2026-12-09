package com.punchmega.core.mega

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

object MegaHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 32 })
        .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true).build()
}
