/*
 * Copyright (C) 2023-24 Paranoid Android
 * Adapted for standalone ColorOS 17 / MTK 9500s (libswdapaidl.so)
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lunaris.dolby.audio

import android.media.audiofx.AudioEffect
import org.lunaris.dolby.DolbyConstants
import org.lunaris.dolby.DolbyConstants.DsParam
import java.util.UUID
import org.lsposed.hiddenapibypass.HiddenApiBypass

class DolbyAudioEffect(priority: Int, audioSession: Int) {

    private val effect: AudioEffect? = getOrCreateSharedEffect(priority, audioSession)

    val isAvailable: Boolean
        get() = effect != null

    var enabled: Boolean
        get() = effect?.enabled ?: false
        set(value) {
            runCatching { effect?.enabled = value }
                .onFailure { DolbyConstants.dlog(TAG, "Failed setting enabled=$value: ${it.message}") }
        }

    val id: Int
        get() = effect?.id ?: 0

    fun hasControl(): Boolean = runCatching { effect?.hasControl() ?: false }.getOrDefault(false)

    fun setEnabled(enabled: Boolean): Int = runCatching { effect?.setEnabled(enabled) ?: -1 }.getOrDefault(-1)

    fun release() {
        synchronized(effectLock) {
            val fx = sharedEffect
            if (fx != null && !runCatching { fx.hasControl() }.getOrDefault(false)) {
                runCatching { fx.release() }
                sharedEffect = null
            }
        }
    }

    var dsOn: Boolean
        get() = getIntParam(EFFECT_PARAM_ENABLE) == 1
        set(value) {
            setIntParam(EFFECT_PARAM_ENABLE, if (value) 1 else 0)
            enabled = value
        }

    var profile: Int
        get() = getIntParam(EFFECT_PARAM_PROFILE)
        set(value) {
            setIntParam(EFFECT_PARAM_PROFILE, value)
        }

    private fun setParam(param: Int, value: ByteArray): Int {
        val fx = effect ?: return -1
        return runCatching {
            setParameterMethod.invoke(fx, param, value) as Int
        }.getOrElse {
            DolbyConstants.dlog(TAG, "setParam($param) failed: ${it.message}")
            -1
        }
    }

    private fun getParam(param: Int, value: ByteArray): Int {
        val fx = effect ?: return -1
        return runCatching {
            getParameterMethod.invoke(fx, param, value) as Int
        }.getOrElse {
            DolbyConstants.dlog(TAG, "getParam($param) failed: ${it.message}")
            -1
        }
    }

    private fun checkStatus(status: Int) {
        if (status < 0) {
            DolbyConstants.dlog(TAG, "AudioEffect status error: $status")
        }
    }

    private fun setIntParam(param: Int, value: Int) {
        if (effect == null) return
        DolbyConstants.dlog(TAG, "setIntParam($param, $value)")
        val buf = ByteArray(12)
        int32ToByteArray(param, buf, 0)
        int32ToByteArray(1, buf, 4)
        int32ToByteArray(value, buf, 8)
        checkStatus(setParam(EFFECT_PARAM_CPDP_VALUES, buf))
    }

    private fun getIntParam(param: Int): Int {
        if (effect == null) return 0
        val buf = ByteArray(12)
        int32ToByteArray(param, buf, 0)
        checkStatus(getParam(EFFECT_PARAM_CPDP_VALUES + param, buf))
        return byteArrayToInt32(buf).also {
            DolbyConstants.dlog(TAG, "getIntParam($param): $it")
        }
    }

    fun resetProfileSpecificSettings(profile: Int = this.profile) {
        if (effect == null) return
        DolbyConstants.dlog(TAG, "resetProfileSpecificSettings: profile=$profile")
        setIntParam(EFFECT_PARAM_RESET_PROFILE_SETTINGS, profile)
    }

    fun setDapParameter(param: DsParam, values: IntArray, profile: Int = this.profile) {
        if (effect == null) return
        DolbyConstants.dlog(TAG, "setDapParameter: profile=$profile param=$param")
        val length = values.size
        val buf = ByteArray((length + 4) * 4)
        int32ToByteArray(EFFECT_PARAM_SET_PROFILE_PARAMETER, buf, 0)
        int32ToByteArray(length + 1, buf, 4)
        int32ToByteArray(profile, buf, 8)
        int32ToByteArray(param.id, buf, 12)
        int32ArrayToByteArray(values, buf, 16)
        checkStatus(setParam(EFFECT_PARAM_CPDP_VALUES, buf))
    }

    fun setDapParameter(param: DsParam, enable: Boolean, profile: Int = this.profile) =
        setDapParameter(param, intArrayOf(if (enable) 1 else 0), profile)

    fun setDapParameter(param: DsParam, value: Int, profile: Int = this.profile) =
        setDapParameter(param, intArrayOf(value), profile)

    fun getDapParameter(param: DsParam, profile: Int = this.profile): IntArray {
        if (effect == null) return IntArray(param.length)
        DolbyConstants.dlog(TAG, "getDapParameter: profile=$profile param=$param")
        val length = param.length
        val buf = ByteArray((length + 2) * 4)
        val p = (param.id shl 16) + (profile shl 8) + EFFECT_PARAM_GET_PROFILE_PARAMETER
        checkStatus(getParam(p, buf))
        return byteArrayToInt32Array(buf, length)
    }

    fun getDapParameterBool(param: DsParam, profile: Int = this.profile): Boolean =
        getDapParameter(param, profile)[0] == 1

    fun getDapParameterInt(param: DsParam, profile: Int = this.profile): Int =
        getDapParameter(param, profile)[0]

    companion object {
        private const val TAG = "DolbyAudioEffect"

        init {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions("")
            }
        }
        private val effectLock = Any()
        @Volatile
        private var sharedEffect: AudioEffect? = null

        private fun getOrCreateSharedEffect(priority: Int, audioSession: Int): AudioEffect? {
            synchronized(effectLock) {
                val existing = sharedEffect
                if (existing != null) return existing
                return createAudioEffect(priority, audioSession).also {
                    sharedEffect = it
                    DolbyConstants.dlog(TAG, "Shared AudioEffect created: id=${it?.id}, enabled=${it?.enabled}, hasControl=${it?.hasControl()}")
                }
            }
        }
        private val EFFECT_TYPE_NULL = UUID.fromString("ec7178ec-e5e1-4432-a3f4-4657e6795210")
        private val EFFECT_TYPE_DAP = UUID.fromString("9d4921da-8225-4f29-aefa-39537a04bcaa")
        private val EFFECT_UUID_SW_DAP = UUID.fromString("6ab06da4-c516-4611-8166-452799218539")

        private const val EFFECT_PARAM_ENABLE = 0
        private const val EFFECT_PARAM_CPDP_VALUES = 5
        private const val EFFECT_PARAM_PROFILE = 0xA000000
        private const val EFFECT_PARAM_SET_PROFILE_PARAMETER = 0x1000000
        private const val EFFECT_PARAM_GET_PROFILE_PARAMETER = 0x1000005
        private const val EFFECT_PARAM_RESET_PROFILE_SETTINGS = 0xC000000

        private val audioEffectCtor by lazy {
            AudioEffect::class.java.getConstructor(
                UUID::class.java,
                UUID::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
        }

        private val setParameterMethod by lazy {
            AudioEffect::class.java.getMethod(
                "setParameter",
                Int::class.javaPrimitiveType,
                ByteArray::class.java
            ).apply { isAccessible = true }
        }

        private val getParameterMethod by lazy {
            AudioEffect::class.java.getMethod(
                "getParameter",
                Int::class.javaPrimitiveType,
                ByteArray::class.java
            ).apply { isAccessible = true }
        }

        private fun createAudioEffect(priority: Int, audioSession: Int): AudioEffect? {
            val candidates = linkedSetOf<Pair<UUID, UUID>>().apply {
                add(EFFECT_TYPE_DAP to EFFECT_UUID_SW_DAP)
                add(EFFECT_TYPE_NULL to EFFECT_UUID_SW_DAP)
                add(EFFECT_TYPE_NULL to EFFECT_TYPE_DAP)
                add(EFFECT_TYPE_DAP to EFFECT_TYPE_DAP)
                runCatching {
                    @Suppress("DEPRECATION")
                    AudioEffect.queryEffects()?.forEach { desc ->
                        val name = desc.name.orEmpty().lowercase()
                        val impl = desc.implementor.orEmpty().lowercase()
                        if (name.contains("dolby") || name.contains("dap") ||
                            impl.contains("dolby") || impl.contains("dap") ||
                            desc.type == EFFECT_TYPE_DAP || desc.uuid == EFFECT_UUID_SW_DAP
                        ) {
                            DolbyConstants.dlog(
                                TAG,
                                "Discovered effect: name=${desc.name} type=${desc.type} uuid=${desc.uuid}"
                            )
                            add(desc.type to desc.uuid)
                            add(EFFECT_TYPE_NULL to desc.uuid)
                        }
                    }
                }
            }

            for ((typeUuid, implUuid) in candidates) {
                try {
                    val created = audioEffectCtor.newInstance(typeUuid, implUuid, priority, audioSession)
                    DolbyConstants.dlog(TAG, "Bound AudioEffect type=$typeUuid uuid=$implUuid")
                    return created
                } catch (e: Throwable) {
                    DolbyConstants.dlog(TAG, "Failed type=$typeUuid uuid=$implUuid: ${e.cause ?: e}")
                }
            }
            DolbyConstants.dlog(TAG, "No compatible Dolby AudioEffect initialized; running in safe no-crash mode")
            return null
        }

        private fun int32ToByteArray(value: Int, dst: ByteArray, index: Int) {
            var idx = index
            dst[idx++] = (value and 0xff).toByte()
            dst[idx++] = ((value ushr 8) and 0xff).toByte()
            dst[idx++] = ((value ushr 16) and 0xff).toByte()
            dst[idx] = ((value ushr 24) and 0xff).toByte()
        }

        private fun byteArrayToInt32(ba: ByteArray): Int {
            return ((ba[3].toInt() and 0xff) shl 24) or
                    ((ba[2].toInt() and 0xff) shl 16) or
                    ((ba[1].toInt() and 0xff) shl 8) or
                    (ba[0].toInt() and 0xff)
        }

        private fun int32ArrayToByteArray(src: IntArray, dst: ByteArray, index: Int) {
            var idx = index
            for (x in src) {
                dst[idx++] = (x and 0xff).toByte()
                dst[idx++] = ((x ushr 8) and 0xff).toByte()
                dst[idx++] = ((x ushr 16) and 0xff).toByte()
                dst[idx++] = ((x ushr 24) and 0xff).toByte()
            }
        }

        private fun byteArrayToInt32Array(ba: ByteArray, dstLength: Int): IntArray {
            val srcLength = ba.size shr 2
            val dst = IntArray(dstLength.coerceAtMost(srcLength))
            for (i in dst.indices) {
                dst[i] = ((ba[i * 4 + 3].toInt() and 0xff) shl 24) or
                        ((ba[i * 4 + 2].toInt() and 0xff) shl 16) or
                        ((ba[i * 4 + 1].toInt() and 0xff) shl 8) or
                        (ba[i * 4].toInt() and 0xff)
            }
            return dst
        }
    }
}
