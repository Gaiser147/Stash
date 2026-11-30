package com.stash.core.common

/** Bridges Companion setup to encrypted preferences without a download-module dependency. */
interface CompanionServerSetupSink {
    suspend fun acceptNavidromeAccount(url: String, username: String, password: String)
    suspend fun acceptIngestConnection(url: String, token: String)
}
