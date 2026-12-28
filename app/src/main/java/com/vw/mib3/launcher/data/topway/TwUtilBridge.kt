package com.vw.mib3.launcher.data.topway

import android.os.Handler
import android.util.Log
import java.lang.reflect.Method

/**
 * Safe reflection bridge to Topway TS10's system-bootclasspath `android.tw.john.TWUtil`.
 *
 * Every factory Topway app (`com.tw.car`, `com.tw.radio`, `com.tw.bt`, `com.tw.service.xt`)
 * communicates directly with the MCU/CAN/Radio/BT hardware via `TWUtil` without needing
 * `sharedUserId` or root permissions. On non-Topway devices or emulators, every call no-ops
 * cleanly with zero crashes.
 */
class TwUtilBridge(private val tag: String) {

    companion object {
        private const val TWUTIL_CLASS = "android.tw.john.TWUtil"
        private const val TWOBJECT_CLASS = "android.tw.john.TWUtil\$TWObject"

        @Volatile
        private var cachedClass: Class<*>? = null
        @Volatile
        private var checkedAvailability = false

        fun isAvailable(): Boolean {
            if (!checkedAvailability) {
                checkedAvailability = true
                cachedClass = try {
                    Class.forName(TWUTIL_CLASS)
                } catch (_: Throwable) {
                    null
                }
            }
            return cachedClass != null
        }

        /**
         * Safely reads `obj3` and `obj4` fields from an `android.tw.john.TWUtil$TWObject`
         * payload (used by Topway BT ID3 / Radio RDS / MCU messages).
         */
        fun extractTwObjectFields(obj: Any?): Pair<Any?, Any?>? {
            if (obj == null) return null
            val cls = obj.javaClass
            if (cls.name != TWOBJECT_CLASS && !cls.name.endsWith("TWObject")) return null
            return try {
                val obj3 = runCatching { cls.getField("obj3").get(obj) }.getOrNull()
                val obj4 = runCatching { cls.getField("obj4").get(obj) }.getOrNull()
                obj3 to obj4
            } catch (_: Throwable) {
                null
            }
        }
    }

    private var instance: Any? = null
    private var openShortsMethod: Method? = null
    private var openShortsIntMethod: Method? = null
    private var startMethod: Method? = null
    private var stopMethod: Method? = null
    private var closeMethod: Method? = null
    private var addHandlerMethod: Method? = null
    private var removeHandlerMethod: Method? = null
    private var write1Method: Method? = null
    private var write2Method: Method? = null
    private var write3Method: Method? = null
    private var write4Method: Method? = null

    @Volatile
    var isOpened: Boolean = false
        private set

    @Volatile
    var lastError: String? = null
        private set

    fun open(channels: ShortArray, baudOrFlag: Int? = null, moduleId: Int? = null): Boolean {
        if (isOpened) return true
        if (!isAvailable()) {
            lastError = "TWUtil no presente en ROM"
            return false
        }
        val cls = cachedClass ?: return false
        return try {
            val inst = if (moduleId != null) {
                runCatching {
                    cls.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(moduleId)
                }.getOrElse {
                    cls.getDeclaredConstructor().newInstance()
                }
            } else {
                cls.getDeclaredConstructor().newInstance()
            }
            openShortsMethod = cls.getMethod("open", ShortArray::class.java)
            openShortsIntMethod = runCatching {
                cls.getMethod("open", ShortArray::class.java, Int::class.javaPrimitiveType)
            }.getOrNull()
            startMethod = cls.getMethod("start")
            stopMethod = cls.getMethod("stop")
            closeMethod = cls.getMethod("close")
            addHandlerMethod = cls.getMethod("addHandler", String::class.java, Handler::class.java)
            removeHandlerMethod = cls.getMethod("removeHandler", String::class.java)
            write1Method = runCatching {
                cls.getMethod("write", Int::class.javaPrimitiveType)
            }.getOrNull()
            write2Method = runCatching {
                cls.getMethod("write", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            }.getOrNull()
            write3Method = runCatching {
                cls.getMethod(
                    "write",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull()
            write4Method = runCatching {
                cls.getMethod(
                    "write",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Any::class.java
                )
            }.getOrNull()

            val rc = if (baudOrFlag != null && openShortsIntMethod != null) {
                (openShortsIntMethod!!.invoke(inst, channels, baudOrFlag) as? Int) ?: -1
            } else {
                (openShortsMethod!!.invoke(inst, channels) as? Int) ?: -1
            }

            if (rc == 0) {
                instance = inst
                startMethod?.invoke(inst)
                isOpened = true
                lastError = null
                Log.i(tag, "TWUtil(mod=$moduleId) opened & started (channels=${channels.size}, baud=$baudOrFlag)")
                true
            } else {
                lastError = "TWUtil(mod=$moduleId).open() rc=$rc"
                Log.w(tag, "TWUtil(mod=$moduleId).open() returned non-zero: $rc")
                false
            }
        } catch (t: Throwable) {
            lastError = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            Log.w(tag, "Unable to open TWUtil(mod=$moduleId): $lastError")
            false
        }
    }

    fun addHandler(name: String, handler: Handler): Boolean {
        val inst = instance ?: return false
        return try {
            addHandlerMethod?.invoke(inst, name, handler)
            true
        } catch (t: Throwable) {
            Log.w(tag, "TWUtil.addHandler($name) failed", t)
            false
        }
    }

    fun removeHandler(name: String) {
        val inst = instance ?: return
        try {
            removeHandlerMethod?.invoke(inst, name)
        } catch (_: Throwable) {
        }
    }

    fun write(what: Int): Int {
        val inst = instance ?: return -1
        return try {
            (write1Method?.invoke(inst, what) as? Int) ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    fun write(what: Int, arg1: Int): Int {
        val inst = instance ?: return -1
        return try {
            (write2Method?.invoke(inst, what, arg1) as? Int) ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    fun write(what: Int, arg1: Int, arg2: Int): Int {
        val inst = instance ?: return -1
        return try {
            (write3Method?.invoke(inst, what, arg1, arg2) as? Int) ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    fun write(what: Int, arg1: Int, arg2: Int, payload: Any?): Int {
        val inst = instance ?: return -1
        val m = write4Method ?: run {
            Log.w(tag, "TWUtil.write(int,int,int,Object) method not found")
            return -2
        }
        return try {
            (m.invoke(inst, what, arg1, arg2, payload) as? Int) ?: -1
        } catch (t: Throwable) {
            Log.w(tag, "TWUtil.write(0x${what.toString(16)}, $arg1, $arg2, obj) failed: ${t.cause?.message ?: t.message}")
            -3
        }
    }

    fun close(handlerName: String? = null) {
        if (!isOpened) return
        val inst = instance
        isOpened = false
        instance = null
        if (inst != null) {
            try {
                if (handlerName != null) removeHandlerMethod?.invoke(inst, handlerName)
                stopMethod?.invoke(inst)
                closeMethod?.invoke(inst)
            } catch (_: Throwable) {
            }
        }
    }
}
