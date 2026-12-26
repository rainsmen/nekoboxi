package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.DataValidationException
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.ChainBean

/**
 * Resolves proxy chains and group front/landing hops while enforcing a shared
 * expansion budget across all chains built for a single sing-box configuration.
 */
internal class ChainBudgetResolver(
    maxExpansion: Int = 4096,
    private val maxDepth: Int = 128,
    private val groupLookup: (Long) -> ProxyGroup? = { SagerDatabase.groupDao.getById(it) },
    private val proxyLookup: (Long) -> ProxyEntity? = { SagerDatabase.proxyDao.getById(it) },
    private val batchLookup: (List<Long>) -> List<ProxyEntity> = { SagerDatabase.proxyDao.getEntities(it) },
) {
    private val budgetLimit = maxExpansion
    private var chainExpansionRemaining = maxExpansion

    fun resolveChainInternal(
        entity: ProxyEntity,
        path: MutableSet<Long> = linkedSetOf(),
    ): MutableList<ProxyEntity> {
        if (--chainExpansionRemaining < 0) {
            throw DataValidationException(DataValidationException.Reason.CHAIN_TOO_LARGE, budgetLimit)
        }
        val bean = entity.requireBean()
        if (bean !is ChainBean) return mutableListOf(entity)
        require(path.add(entity.id)) { "Circular proxy chain at profile ${entity.id}" }
        require(path.size <= maxDepth) { "Proxy chain exceeds $maxDepth nesting levels" }
        try {
            if (bean.proxies.size > chainExpansionRemaining) {
                throw DataValidationException(DataValidationException.Reason.CHAIN_TOO_LARGE, budgetLimit)
            }
            val beansMap = batchLookup(bean.proxies).associateBy { it.id }
            val beanList = ArrayList<ProxyEntity>()
            for (proxyId in bean.proxies) {
                val item = requireNotNull(beansMap[proxyId]) {
                    "Proxy chain refers to missing profile $proxyId"
                }
                beanList.addAll(resolveChainInternal(item, path))
            }
            if (beanList.isEmpty()) {
                throw DataValidationException(
                    DataValidationException.Reason.EMPTY_CHAIN,
                    entity.displayName(),
                )
            }
            return beanList
        } finally {
            path.remove(entity.id)
        }
    }

    fun resolveChain(entity: ProxyEntity): MutableList<ProxyEntity> {
        val thisGroup = groupLookup(entity.groupId)
        val frontProxy = thisGroup?.frontProxy?.takeIf { it > 0 }?.let(proxyLookup)
        val landingProxy = thisGroup?.landingProxy?.takeIf { it > 0 }?.let(proxyLookup)
        require(thisGroup == null || thisGroup.frontProxy <= 0 || frontProxy != null) {
            "Missing front proxy"
        }
        require(thisGroup == null || thisGroup.landingProxy <= 0 || landingProxy != null) {
            "Missing landing proxy"
        }
        val list = resolveChainInternal(entity).asReversed().toMutableList()
        if (frontProxy != null) {
            list.addAll(resolveChainInternal(frontProxy).asReversed())
        }
        if (landingProxy != null) {
            list.addAll(0, resolveChainInternal(landingProxy).asReversed())
        }
        return list
    }
}
