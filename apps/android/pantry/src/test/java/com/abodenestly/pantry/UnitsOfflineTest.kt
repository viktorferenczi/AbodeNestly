package com.abodenestly.pantry

import android.content.Context
import com.abodenestly.core.api.ApiFailure
import com.abodenestly.core.api.ApiResult
import com.abodenestly.core.api.FakeApiService
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.UnitConversionRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/**
 * TESTING §6 for PANT-13, which departs from AC4: `unit_conversion` has no `id`, so `/sync` cannot carry it. A save is a direct write
 * that needs a connection; offline it fails and stores nothing, while the list and D2's converted figure read the local rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnitsOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val registry = DatabaseRegistry(context)
    private val household = uuid(1)
    private val api = FakeApiService()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        registry.close()
    }

    private fun viewModel(withApi: Boolean = true) = PantryViewModel(
        household, registry, kick = {}, isOnline = MutableStateFlow(true),
        now = { Instant.parse("2026-12-05T08:00:00Z") }, newId = { "n1" }, delayer = { CompletableDeferred<Unit>().await() },
        today = { LocalDate.of(2026, 12, 5) }, scope = scope, api = if (withApi) api else null,
    )

    private fun stored() = runBlocking { registry.unitConversionRows(household).first() }

    @Test
    fun `PANT-13 a saved conversion goes to the server, lands locally and queues nothing`() = runBlocking {
        registry.open(household)
        val vm = viewModel()
        assertTrue(vm.saveConversion(" kg ", "g", 1000.0))
        assertEquals(listOf(FakeApiService.Call.UpsertUnitConversion(household, "kg", "g", 1000.0)), api.calls)
        assertEquals(listOf(UnitConversionRecord("kg", "g", 1000.0)), stored())
        assertEquals(0, registry.outboxForTesting().size)
        // The same pair changes its factor.
        assertTrue(vm.saveConversion("kg", "g", 1001.0))
        assertEquals(listOf(UnitConversionRecord("kg", "g", 1001.0)), stored())
    }

    @Test
    fun `PANT-13 offline the save fails and nothing is stored or queued`() = runBlocking {
        registry.open(household)
        api.upsertUnitConversionResult = ApiResult.Failure(ApiFailure.Network)
        val vm = viewModel()
        assertFalse(vm.saveConversion("kg", "g", 1000.0))
        assertEquals(emptyList<UnitConversionRecord>(), stored())
        assertEquals(0, registry.outboxForTesting().size)
        // Back online, the same save goes through.
        api.upsertUnitConversionResult = ApiResult.Success(Unit)
        assertTrue(vm.saveConversion("kg", "g", 1000.0))
        assertEquals(1, stored().size)
    }

    @Test
    fun `PANT-13 an invalid pair never reaches the server, and a model without an API cannot save`() = runBlocking {
        registry.open(household)
        val vm = viewModel()
        assertFalse(vm.saveConversion("kg", "KG", 2.0))
        assertFalse(vm.saveConversion("kg", "g", 0.0))
        assertFalse(vm.saveConversion("", "g", 2.0))
        assertFalse(vm.saveConversion("kg", "g", Double.NaN))
        assertEquals(emptyList<FakeApiService.Call>(), api.calls)
        assertFalse(viewModel(withApi = false).saveConversion("kg", "g", 1000.0))
    }
}
