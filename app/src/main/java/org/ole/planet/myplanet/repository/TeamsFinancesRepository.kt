package org.ole.planet.myplanet.repository

import kotlinx.coroutines.flow.Flow
import org.ole.planet.myplanet.model.Transaction
import org.ole.planet.myplanet.utils.UriAttachment

interface TeamsFinancesRepository {
    suspend fun getTeamTransactionsWithBalance(
        teamId: String, startDate: Long? = null,
        endDate: Long? = null, sortAscending: Boolean = false
    ): Flow<List<Transaction>>
    suspend fun createTransaction(
        teamId: String, type: String, note: String, amount: Double, date: Long,
        parentCode: String?, planetCode: String?, images: List<UriAttachment> = emptyList()
    ): Result<Unit>
    suspend fun updateTransaction(
        transactionId: String, type: String, note: String, amount: Double, date: Long,
        keptImageNames: List<String>, newImages: List<UriAttachment> = emptyList()
    ): Result<Unit>
}
