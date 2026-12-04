package com.stash.data.download.companion

import com.stash.core.common.CompanionServerSetupSink
import com.stash.data.download.export.NavidromeExportPreferences
import com.stash.data.download.navidrome.NavidromeServerPreferences
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CompanionServerSetupSinkImpl @Inject constructor(
    private val account: NavidromeServerPreferences,
    private val export: NavidromeExportPreferences,
) : CompanionServerSetupSink {
    override suspend fun acceptNavidromeAccount(url: String, username: String, password: String) {
        require(password.isNotBlank()) { "Muse supplied no Navidrome password." }
        account.saveConnection(url, username, password, configuredByMuse = true)
    }

    override suspend fun acceptIngestConnection(url: String, token: String) {
        require(token.isNotBlank()) { "Muse supplied no ingest token." }
        export.saveConnection(url, token, configuredByMuse = true)
    }
}
