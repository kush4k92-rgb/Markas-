package com.vesper.assistant.core.config

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

/**
 * Shared warm HTTP/2 OkHttpClient singleton eliminating repeated TLS handshakes
 * across Chat streaming, Model Discovery, Planner, Voice Previews, Updater, and License checks.
 */
object VesperHttpClient {

    private val sharedPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedPool)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Returns a derived client sharing the same HTTP/2 ConnectionPool with a custom read timeout
     * (e.g., 6s first-byte failover guard for Priority 1 -> Priority 2 switching).
     */
    fun withReadTimeout(seconds: Long): OkHttpClient =
        shared.newBuilder()
            .readTimeout(seconds.coerceIn(4L, 120L), TimeUnit.SECONDS)
            .build()

    /**
     * Derived client sharing the same pool with a tight timeout for fast WebSocket/planner probes.
     */
    val fastFailover: OkHttpClient by lazy {
        shared.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
