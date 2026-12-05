package de.ernaehrung.demo.data.offers

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import de.expressshopping.pricebridge.IPriceService
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class EdekaPriceFailure(val code: String) : Exception(code)

internal class EdekaPriceServiceClient(context: Context) {
    private val app = context.applicationContext

    suspend fun query(
        market: EdekaMarket,
        point: EdekaMarketPoint,
        input: String,
        byEan: Boolean
    ): EdekaPriceSnapshot = transactions.withLock {
        require(point.inGermany())
        require(if (byEan) hasEdekaGtinLength(input) else input.length in 1..128 &&
            input == input.trim() && input.none(Char::isISOControl))
        withContext(Dispatchers.IO) { queryInService(market, point, input, byEan) }
    }

    private suspend fun queryInService(
        market: EdekaMarket, point: EdekaMarketPoint, input: String, byEan: Boolean
    ): EdekaPriceSnapshot {
        verifyService()
        val binding = EdekaPriceConnection()
        val registered = try {
            app.bindService(Intent().setComponent(component), binding, Context.BIND_AUTO_CREATE)
        } catch (_: SecurityException) {
            fail("SIGNATURE_REQUIRED")
        }
        try {
            if (!registered) fail("SERVICE_UNAVAILABLE")
            val service = withTimeoutOrNull(12_000) { binding.connected.await() } ?: fail("TIMEOUT")
            try {
                val guid = resolveMarket(service, market, point)
                val ready = withTimeoutOrNull(35_000) {
                    var current = reply(service.ensureMarketSession())
                    while (current.code == "SESSION_STARTING") {
                        delay(450)
                        current = reply(service.getStatus())
                    }
                    current
                } ?: fail("TIMEOUT")
                val confirmed = if (ready.payload["activeMarketGuid"] == null) reply(service.getStatus()) else ready
                checkActiveMarket(confirmed, guid)
                currentCoroutineContext().ensureActive()
                val product = reply(if (byEan) service.getProductByEan(input) else service.searchProducts(input))
                product.expect("OK")
                val rows = EdekaPricePayload.readProducts(product.payload, guid, input.takeIf { byEan })
                checkActiveMarket(reply(service.getStatus()), guid)
                return EdekaPriceSnapshot(market, rows, Instant.now(), product.payload["partial"] == true)
            } finally {
                // The module's stopService closes the binder. Session changes go
                // through its guarded ensureMarketSession operation.
                runCatching { service.stopService() }
            }
        } catch (_: RemoteException) {
            fail("SERVICE_UNAVAILABLE")
        } finally {
            // Android requires the unbind attempt even when bindService returned false.
            runCatching { app.unbindService(binding) }
        }
    }

    private suspend fun resolveMarket(
        service: IPriceService, market: EdekaMarket, point: EdekaMarketPoint
    ): String = withTimeoutOrNull(20_000) {
        fun lookup(): Reply {
            // Geocoded address estimate, not a sensor measurement.
            val location = service.setCurrentLocation(point.latitude, point.longitude, 100f, System.currentTimeMillis())
                ?: fail("PROVIDER_RESPONSE_INVALID")
            reply(location).expect("LOCATION_ACCEPTED")
            val resolved = location.getBundle("marketLookup") ?: fail("MARKET_UNVERIFIED")
            if (!location.getBoolean("locationStillCurrent", true) ||
                !resolved.getBoolean("locationStillCurrent", true)) fail("LOCATION_CHANGED")
            return reply(resolved)
        }

        var resolved = lookup()
        while (resolved.code in setOf("RUNTIME_INITIALIZING", "BUSY")) {
            delay(650)
            resolved = lookup()
        }
        resolved.expect("MARKET_FOUND")
        val evidence = EdekaPricePayload.market(resolved.payload) ?: fail("MARKET_UNVERIFIED")
        EdekaPricePayload.matchMarket(evidence, market) ?: fail("MARKET_LOCATION_MISMATCH")
    } ?: fail("TIMEOUT")

    private fun verifyService() {
        val packages = app.packageManager
        @Suppress("DEPRECATION")
        val info = try {
            packages.getServiceInfo(component, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            fail("SERVICE_UNAVAILABLE")
        }
        if (!info.exported || !info.enabled || info.permission != PERMISSION ||
            packages.checkSignatures(app.packageName, component.packageName) != PackageManager.SIGNATURE_MATCH ||
            packages.checkPermission(PERMISSION, app.packageName) != PackageManager.PERMISSION_GRANTED)
            fail("SIGNATURE_REQUIRED")
    }

    private class EdekaPriceConnection : ServiceConnection {
        val connected = CompletableDeferred<IPriceService>()
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (name == component) connected.complete(IPriceService.Stub.asInterface(binder))
            else unavailable()
        }
        override fun onServiceDisconnected(name: ComponentName) { unavailable() }
        override fun onBindingDied(name: ComponentName) { unavailable() }
        override fun onNullBinding(name: ComponentName) { unavailable() }
        private fun unavailable() {
            connected.completeExceptionally(EdekaPriceFailure("SERVICE_UNAVAILABLE"))
        }
    }

    private data class Reply(val ok: Boolean, val code: String, val payload: Map<String, Any?>) {
        fun expect(required: String) {
            if (!ok || code != required) fail(code)
        }
    }

    private fun reply(bundle: Bundle?): Reply {
        val response = bundle ?: fail("PROVIDER_RESPONSE_INVALID")
        val code = response.getString("code")?.takeIf { it.matches(Regex("[A-Z_]{1,60}")) }
            ?: fail("PROVIDER_RESPONSE_INVALID")
        val json = response.getString("json")
        val payload = if (json.isNullOrBlank()) emptyMap() else OfferJson.read(json)
        return Reply(response.getBoolean("ok"), code, payload)
    }

    private fun checkActiveMarket(ready: Reply, guid: String) {
        ready.expect("READY")
        val requested = ready.payload["requestedMarketGuid"]
        if (ready.payload["activeMarketGuid"] != guid || (requested != null && requested != guid))
            fail("MARKET_LOCATION_MISMATCH")
    }

    private companion object {
        val transactions = Mutex()
        val component = ComponentName("com.pentlandfirth.whizcart", "de.expressshopping.pricebridge.PriceService")
        const val PERMISSION = "de.expressshopping.pricebridge.permission.QUERY_PRODUCTS"
        fun fail(code: String): Nothing = throw EdekaPriceFailure(code)
    }
}
