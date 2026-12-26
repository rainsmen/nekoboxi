package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.group.RawUpdater
import moe.matsuri.nb4a.Protocols
import java.io.InputStream
import java.util.zip.ZipInputStream

internal object ConfigurationProfileActions {

    suspend fun parseImportedStream(
        fileName: String?,
        openStream: () -> InputStream,
    ): List<AbstractBean> {
        val proxies = mutableListOf<AbstractBean>()
        if (fileName != null && fileName.endsWith(".zip")) {
            ZipInputStream(openStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val fileText = zip.bufferedReader().readText()
                    RawUpdater.parseRaw(fileText, entry.name)?.let { proxies.addAll(it) }
                    zip.closeEntry()
                }
            }
        } else {
            val fileText = openStream().use { it.bufferedReader().readText() }
            RawUpdater.parseRaw(fileText, fileName ?: "")?.let { proxies.addAll(it) }
        }
        return proxies
    }

    suspend fun clearGroupTestResults(groupId: Long): Int {
        val profiles = SagerDatabase.proxyDao.getByGroup(groupId)
        val toClear = mutableListOf<ProxyEntity>()
        for (profile in profiles) {
            if (profile.status != 0) {
                profile.status = 0
                profile.ping = 0
                profile.error = null
                toClear.add(profile)
            }
        }
        if (toClear.isNotEmpty()) {
            ProfileManager.updateTestResults(toClear)
        }
        return toClear.size
    }

    fun collectUnavailableProfiles(profiles: List<ProxyEntity>): List<ProxyEntity> {
        return profiles.filter { it.status != 0 && it.status != 1 }
    }

    fun collectDuplicateProfiles(profiles: List<ProxyEntity>): List<ProxyEntity> {
        val duplicates = mutableListOf<ProxyEntity>()
        val uniqueProxies = LinkedHashSet<Protocols.Deduplication>()
        for (profile in profiles) {
            val proxy = Protocols.Deduplication(profile.requireBean(), profile.displayType())
            if (!uniqueProxies.add(proxy)) {
                duplicates += profile
            }
        }
        return duplicates
    }

    fun formatDuplicatePreview(duplicates: List<ProxyEntity>, maxItems: Int = 20): String {
        return duplicates.mapIndexedNotNull { index, proxyEntity ->
            when {
                index < maxItems -> proxyEntity.displayName()
                index == maxItems -> "......"
                else -> null
            }
        }.joinToString("\n")
    }
}
