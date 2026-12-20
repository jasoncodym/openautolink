package com.openautolink.app.track

import android.content.Context
import android.util.Log

/**
 * Fork addition: subscribes to PERF_VEHICLE_SPEED (m/s) through the car API by reflection, the
 * same way OAL's vehicle-data forwarder does. Needs the CAR_SPEED runtime permission; if anything
 * is missing it simply reports nothing and the track screen falls back to GPS speed.
 */
class CarSpeedReader(private val onSpeed: (metresPerSecond: Float) -> Unit) {
    private var car: Any? = null
    private var manager: Any? = null
    private var callback: Any? = null
    var lastError: String? = null
        private set

    fun start(context: Context): Boolean {
        return try {
            val carClass = Class.forName("android.car.Car")
            val c = carClass.getMethod("createCar", Context::class.java).invoke(null, context)
                ?: return fail("Car.createCar returned null")
            car = c
            val service = carClass.getField("PROPERTY_SERVICE").get(null) as String
            val mgr = carClass.getMethod("getCarManager", String::class.java).invoke(c, service)
                ?: return fail("no CarPropertyManager")
            manager = mgr
            val cbClass = Class.forName("android.car.hardware.property.CarPropertyManager\$CarPropertyEventCallback")
            val cb = java.lang.reflect.Proxy.newProxyInstance(cbClass.classLoader, arrayOf(cbClass)) { proxy, method, args ->
                when (method.name) {
                    "onChangeEvent" -> {
                        val value = args?.firstOrNull()
                        val raw = runCatching { value?.javaClass?.getMethod("getValue")?.invoke(value) }.getOrNull()
                        (raw as? Float)?.let(onSpeed)
                        null
                    }
                    "toString" -> "OalTrackSpeedCallback"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    else -> null
                }
            }
            callback = cb
            val ok = subscribe(mgr, cbClass, cb, PERF_VEHICLE_SPEED, 10f)
            if (!ok) fail("subscribe refused (CAR_SPEED not granted?)") else true
        } catch (t: Throwable) {
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            fail("${cause.javaClass.simpleName}: ${cause.message}")
        }
    }

    fun stop() {
        val mgr = manager
        val cb = callback
        if (mgr != null && cb != null) {
            runCatching {
                val m = mgr.javaClass.methods.firstOrNull { it.name == "unsubscribePropertyEvents" && it.parameterTypes.size == 1 }
                    ?: mgr.javaClass.methods.firstOrNull { it.name == "unregisterCallback" && it.parameterTypes.size == 1 }
                m?.invoke(mgr, cb)
            }
        }
        runCatching { car?.javaClass?.getMethod("disconnect")?.invoke(car) }
        car = null; manager = null; callback = null
    }

    private fun subscribe(manager: Any, cbClass: Class<*>, cb: Any, propertyId: Int, rate: Float): Boolean {
        val methods = manager.javaClass.methods
        methods.firstOrNull {
            it.name == "subscribePropertyEvents" && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Float::class.javaPrimitiveType && it.parameterTypes[2] == cbClass
        }?.let { return it.invoke(manager, propertyId, rate, cb) as? Boolean ?: false }
        methods.firstOrNull {
            it.name == "registerCallback" && it.parameterTypes.size == 3 && it.parameterTypes[0] == cbClass &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType && it.parameterTypes[2] == Float::class.javaPrimitiveType
        }?.let { return it.invoke(manager, cb, propertyId, rate) as? Boolean ?: false }
        return false
    }

    private fun fail(msg: String): Boolean {
        lastError = msg
        Log.w(TAG, msg)
        stop()
        return false
    }

    companion object {
        private const val TAG = "OalCarSpeed"
        const val PERF_VEHICLE_SPEED = 0x11600207
    }
}
