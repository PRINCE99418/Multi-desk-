package com.multichat.deck.bridge

import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

object BridgeBinderProtocol {
    const val DESCRIPTOR = "com.multichat.deck.bridge.ICommandBridge"
    const val TRANSACTION_EXECUTE = IBinder.FIRST_CALL_TRANSACTION + 1
    const val ACTION_BINDER_REQUEST = "com.multichat.deck.ACTION_BINDER_REQUEST"
    const val METHOD_REGISTER_BINDER = "registerBinder"
    const val EXTRA_BINDER = "binder"
    const val EXTRA_PKG = "pkg"
    const val EXTRA_STATUS_JSON = "statusJson"
}

object BridgeBinderRegistry {
    private val binders = ConcurrentHashMap<String, IBinder>()
    private val waiters = ConcurrentHashMap<String, CopyOnWriteArrayList<CompletableDeferred<IBinder>>>()

    fun register(pkg: String, binder: IBinder) {
        if (pkg.isBlank()) return
        binders[pkg] = binder
        runCatching {
            binder.linkToDeath(
                {
                    binders.remove(pkg, binder)
                },
                0
            )
        }
        val list = waiters.remove(pkg)
        list?.forEach { deferred ->
            deferred.complete(binder)
        }
    }

    fun getAlive(pkg: String): IBinder? {
        val binder = binders[pkg] ?: return null
        val alive = runCatching { binder.isBinderAlive && binder.pingBinder() }.getOrDefault(false)
        if (!alive) {
            binders.remove(pkg, binder)
            return null
        }
        return binder
    }

    fun clear(pkg: String) {
        binders.remove(pkg)
    }

    suspend fun awaitBinder(pkg: String, timeoutMs: Long): IBinder? {
        getAlive(pkg)?.let { return it }
        val deferred = CompletableDeferred<IBinder>()
        val list = waiters.computeIfAbsent(pkg) { CopyOnWriteArrayList() }
        list.add(deferred)
        // Re-check after adding waiter to close race window
        getAlive(pkg)?.let {
            list.remove(deferred)
            return it
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            list.remove(deferred)
        }
    }

    fun transactCommand(pkg: String, command: SendCommand): SendResponse? {
        val binder = getAlive(pkg) ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(BridgeBinderProtocol.DESCRIPTOR)
            data.writeString(command.toJson())
            val ok = binder.transact(BridgeBinderProtocol.TRANSACTION_EXECUTE, data, reply, 0)
            if (!ok) {
                return SendResponse(ok = false, error = "Binder transaction rejected by $pkg")
            }
            reply.readException()
            val respJson = reply.readString()
                ?: return SendResponse(ok = false, error = "Empty Binder response from $pkg")
            SendResponse.fromJson(respJson)
        } catch (t: Throwable) {
            if (t is android.os.DeadObjectException) {
                binders.remove(pkg, binder)
                return null
            }
            SendResponse(ok = false, error = "Binder error ($pkg): ${t.message ?: t.javaClass.simpleName}")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
