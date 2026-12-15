package com.zenread.data.tts

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech

/** A text-to-speech engine installed on the device (Google, Samsung, MultiTTS, TTS Server…). */
data class SystemTtsEngineInfo(val packageName: String, val label: String)

/**
 * Lists installed TTS engines without binding to any of them: the same query `TextToSpeech`
 * makes, which needs the `TTS_SERVICE` `<queries>` entry in the manifest on Android 11+.
 */
internal object SystemTtsEngines {
    fun installed(context: Context): List<SystemTtsEngineInfo> {
        val pm = context.packageManager
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        return pm.queryIntentServices(intent, 0)
            .mapNotNull { it.serviceInfo }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .map { service ->
                val label = runCatching { service.applicationInfo.loadLabel(pm).toString() }.getOrNull()
                SystemTtsEngineInfo(service.packageName, label?.takeIf { it.isNotBlank() } ?: service.packageName)
            }
            .sortedBy { it.label.lowercase() }
    }

    /** Package of the engine chosen in the system settings, or null when unknown. */
    fun systemDefault(context: Context): String? = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
