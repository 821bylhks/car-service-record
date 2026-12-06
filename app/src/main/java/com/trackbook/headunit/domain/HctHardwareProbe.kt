package com.trackbook.headunit.domain

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import java.io.File

data class VoltageCandidate(
    val source: String,
    val rawValue: String,
    val parsedVolts: Double
)

object HctHardwareProbe {

    private val HCT_PARAMETER_KEYS = listOf(
        "av_voltage=",
        "sta_mcu_voltage=",
        "sta_voltage=",
        "cfg_voltage=",
        "mcu_voltage=",
        "battery_voltage=",
        "car_voltage="
    )

    private val SETTINGS_KEYWORDS = listOf("vol", "bat", "mcu", "pwr", "acc")

    fun scanAllVoltageSources(
        context: Context,
        offsetVolts: Double = 0.0
    ): List<VoltageCandidate> {
        val found = mutableListOf<VoltageCandidate>()

        // 1. HCTManager / CarManager reflection (used by Eonon QCM6125 HCTGQ_HCT status bar)
        queryHctManagerParameters().forEach { (param, raw) ->
            InputValidator.parseVoltageReading(raw, offsetVolts)?.let { volts ->
                found.add(VoltageCandidate("HCTManager($param)", raw, volts))
            }
        }

        // 2. Scan Settings.System & Settings.Global for any voltage/battery key
        scanSettingsNamespace(context, isGlobal = false, offsetVolts = offsetVolts, out = found)
        scanSettingsNamespace(context, isGlobal = true, offsetVolts = offsetVolts, out = found)

        // 3. Scan Android SystemProperties via reflection
        val propKeys = listOf(
            "sys.hct.voltage",
            "persist.sys.hct.voltage",
            "sys.microntek.voltage",
            "sys.fyt.voltage",
            "persist.sys.voltage",
            "ro.hct.voltage",
            "sys.mcu.voltage"
        )
        for (prop in propKeys) {
            val valStr = getSystemProperty(prop) ?: continue
            InputValidator.parseVoltageReading(valStr, offsetVolts)?.let { volts ->
                found.add(VoltageCandidate("Prop:$prop", valStr, volts))
            }
        }

        // 4. Recursive scan of /sys/class/power_supply/* and /sys/class/mcu/*
        scanSysfsDirectory(File("/sys/class/power_supply"), offsetVolts, found)
        scanSysfsDirectory(File("/sys/class/mcu"), offsetVolts, found)
        scanSysfsDirectory(File("/sys/devices/platform/mcu"), offsetVolts, found)

        val extraFiles = listOf(
            "/proc/driver/mcu_voltage",
            "/sys/kernel/debug/mcu_voltage"
        )
        for (path in extraFiles) {
            val f = File(path)
            if (f.exists() && f.canRead()) {
                val txt = runCatching { f.readText().trim() }.getOrNull()
                InputValidator.parseVoltageReading(txt, offsetVolts)?.let { volts ->
                    found.add(VoltageCandidate("Node:$path", txt!!, volts))
                }
            }
        }

        return found.distinctBy { it.source }
    }

    @SuppressLint("PrivateApi", "WrongConstant")
    private fun queryHctManagerParameters(): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val classNames = listOf(
            "android.microntek.HCTManager",
            "android.microntek.CarManager",
            "android.hct.HCTManager",
            "com.microntek.HCTManager"
        )
        for (clsName in classNames) {
            runCatching {
                val cls = Class.forName(clsName)
                val instance = runCatching {
                    cls.getMethod("getInstance").invoke(null)
                }.getOrNull() ?: runCatching {
                    cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                }.getOrNull()

                if (instance != null) {
                    val getParams = cls.methods.firstOrNull {
                        it.name == "getParameters" && it.parameterTypes.size == 1 && it.parameterTypes[0] == String::class.java
                    }
                    if (getParams != null) {
                        for (key in HCT_PARAMETER_KEYS) {
                            val res = (getParams.invoke(instance, key) as? String)?.trim()
                            if (!res.isNullOrBlank()) {
                                val cleaned = res.substringAfter("=").trim()
                                results.add(key to cleaned)
                            }
                        }
                    }
                }
            }
        }
        return results
    }

    private fun scanSettingsNamespace(
        context: Context,
        isGlobal: Boolean,
        offsetVolts: Double,
        out: MutableList<VoltageCandidate>
    ) {
        val uri = if (isGlobal) Settings.Global.CONTENT_URI else Settings.System.CONTENT_URI
        val prefix = if (isGlobal) "Global" else "System"
        runCatching {
            context.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0) ?: continue
                    val value = cursor.getString(1) ?: continue
                    val lower = name.lowercase()
                    if (SETTINGS_KEYWORDS.any { lower.contains(it) }) {
                        InputValidator.parseVoltageReading(value, offsetVolts)?.let { volts ->
                            out.add(VoltageCandidate("$prefix:$name", value, volts))
                        }
                    }
                }
            }
        }
    }

    private fun scanSysfsDirectory(
        rootDir: File,
        offsetVolts: Double,
        out: MutableList<VoltageCandidate>
    ) {
        if (!rootDir.exists() || !rootDir.isDirectory) return
        val children = runCatching { rootDir.listFiles() }.getOrNull() ?: return
        for (entry in children) {
            if (entry.isDirectory) {
                val candidateNames = listOf("voltage_now", "voltage_avg", "voltage_ocv", "voltage", "batt_vol")
                for (cName in candidateNames) {
                    val f = File(entry, cName)
                    if (f.exists() && f.canRead()) {
                        val txt = runCatching { f.readText().trim() }.getOrNull()
                        InputValidator.parseVoltageReading(txt, offsetVolts)?.let { volts ->
                            out.add(VoltageCandidate("Sysfs:${entry.name}/$cName", txt!!, volts))
                        }
                    }
                }
            } else if (entry.isFile && entry.canRead()) {
                val lower = entry.name.lowercase()
                if (lower.contains("vol") || lower.contains("bat")) {
                    val txt = runCatching { entry.readText().trim() }.getOrNull()
                    InputValidator.parseVoltageReading(txt, offsetVolts)?.let { volts ->
                        out.add(VoltageCandidate("Sysfs:${entry.name}", txt!!, volts))
                    }
                }
            }
        }
    }

    @SuppressLint("PrivateApi")
    fun getSystemProperty(key: String): String? {
        return runCatching {
            val spClass = Class.forName("android.os.SystemProperties")
            val getMethod = spClass.getMethod("get", String::class.java, String::class.java)
            (getMethod.invoke(null, key, "") as? String)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
