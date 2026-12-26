package com.v2ray.ang.handler

import com.tencent.mmkv.MMKV
import org.mockito.MockMakers
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.reset
import org.mockito.kotlin.whenever

internal object MmkvTestStorage {
    // The inline mock maker cannot stub MMKV's native lock, unlock and removeValuesForKeys.
    private fun nativeSafeMock(): MMKV =
        Mockito.mock(MMKV::class.java, Mockito.withSettings().mockMaker(MockMakers.SUBCLASS))

    val main: MMKV = nativeSafeMock()
    val subs: MMKV = nativeSafeMock()
    val settings: MMKV = nativeSafeMock()
    val profiles: MMKV = nativeSafeMock()
    val raws: MMKV = nativeSafeMock()
    val affiliations: MMKV = nativeSafeMock()
    val exitCountries: MMKV = nativeSafeMock()

    init {
        mockStatic(MMKV::class.java).use {
            it.`when`<MMKV> { MMKV.mmkvWithID("MAIN", MMKV.MULTI_PROCESS_MODE) }.thenReturn(main)
            it.`when`<MMKV> { MMKV.mmkvWithID("SUB", MMKV.MULTI_PROCESS_MODE) }.thenReturn(subs)
            it.`when`<MMKV> { MMKV.mmkvWithID("SETTING", MMKV.MULTI_PROCESS_MODE) }.thenReturn(settings)
            it.`when`<MMKV> { MMKV.mmkvWithID("PROFILE_FULL_CONFIG", MMKV.MULTI_PROCESS_MODE) }.thenReturn(profiles)
            it.`when`<MMKV> { MMKV.mmkvWithID("SERVER_RAW", MMKV.MULTI_PROCESS_MODE) }.thenReturn(raws)
            it.`when`<MMKV> { MMKV.mmkvWithID("SERVER_AFF", MMKV.MULTI_PROCESS_MODE) }.thenReturn(affiliations)
            it.`when`<MMKV> { MMKV.mmkvWithID("EXIT_COUNTRY", MMKV.MULTI_PROCESS_MODE) }.thenReturn(exitCountries)
            MmkvManager.decodeSubscriptions()
            MmkvManager.decodeSettingsString("test-initialize")
            MmkvManager.decodeServerConfig("test-initialize")
            MmkvManager.decodeServerRaw("test-initialize")
            MmkvManager.decodeServerAffiliationInfo("test-initialize")
            MmkvManager.decodeExitCountry("test-initialize")
        }
    }

    fun ensureInitialized() = Unit

    fun resetAndBind(
        mainValues: MutableMap<String, String> = mutableMapOf(),
        subValues: MutableMap<String, String> = mutableMapOf(),
        profileValues: MutableMap<String, String> = mutableMapOf(),
        rawValues: MutableMap<String, String> = mutableMapOf(),
        affValues: MutableMap<String, String> = mutableMapOf(),
        settingsValues: MutableMap<String, String> = mutableMapOf(),
        settingsBoolValues: MutableMap<String, Boolean> = mutableMapOf(),
        exitCountryValues: MutableMap<String, String> = mutableMapOf(),
    ) {
        val bindings = listOf(
            main to mainValues,
            subs to subValues,
            profiles to profileValues,
            raws to rawValues,
            affiliations to affValues,
            settings to settingsValues,
            exitCountries to exitCountryValues,
        )
        for ((storage, values) in bindings) {
            reset(storage)
            whenever(storage.containsKey(any())).thenAnswer { values.containsKey(it.getArgument<String>(0)) }
            whenever(storage.decodeString(any())).thenAnswer { values[it.getArgument<String>(0)] }
            whenever(storage.decodeString(any(), anyOrNull())).thenAnswer {
                values[it.getArgument<String>(0)] ?: it.getArgument<String?>(1)
            }
            whenever(storage.encode(any<String>(), any<String>())).thenAnswer {
                values[it.getArgument(0)] = it.getArgument(1)
                true
            }
            whenever(storage.allKeys()).thenAnswer { values.keys.toTypedArray() }
            whenever(storage.remove(any())).thenAnswer {
                values.remove(it.getArgument<String>(0))
                storage
            }
            Mockito.doAnswer { inv ->
                inv.getArgument<Array<String>?>(0)?.forEach { values.remove(it) }
                null
            }.`when`(storage).removeValuesForKeys(any())
            Mockito.doAnswer {
                values.clear()
                null
            }.`when`(storage).clearAll()
        }
        whenever(settings.decodeBool(any())).thenAnswer {
            settingsBoolValues[it.getArgument<String>(0)] ?: false
        }
        whenever(settings.decodeBool(any(), any())).thenAnswer {
            settingsBoolValues[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1)
        }
        whenever(settings.encode(any<String>(), any<Boolean>())).thenAnswer {
            settingsBoolValues[it.getArgument(0)] = it.getArgument(1)
            true
        }
    }
}
