package com.latesh.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.net.URI
import java.util.Locale

object SecurityWatchdog {

    data class LinkReport(
        val url: String,
        val riskLevel: String, // LOW, MEDIUM, HIGH
        val score: Int,
        val findings: List<String>,
        val summary: String
    )

    data class SosResult(
        val ok: Boolean,
        val message: String,
        val smsBody: String
    )

    private val SUSPICIOUS_TLDS = setOf(
        "xyz", "top", "click", "gq", "tk", "ml", "cf", "ga", "loan", "vip", "buzz", "work", "zip"
    )

    private val SHORTENERS = setOf(
        "bit.ly", "tinyurl.com", "t.co", "rb.gy", "cutt.ly", "shorturl.at", "is.gd", "ow.ly"
    )

    private val PHISHING_KEYWORDS = listOf(
        "kyc", "verify", "blocked", "suspend", "reward", "lottery", "winner", "free",
        "claim", "refund", "cashback", "upi", "otp", "pin", "login", "secure", "bank",
        "electricity", "bill", "pan", "aadhaar", "parcel", "customs", "update"
    )

    fun extractFirstUrl(text: String): String? {
        val m = Regex("(https?://[^\\s]+|www\\.[^\\s]+)", RegexOption.IGNORE_CASE).find(text)
        return m?.value?.trimEnd('.', ',', ')', ';', '"', '\'')
    }

    fun checkLinkHeuristic(rawUrl: String): LinkReport {
        val trimmed = rawUrl.trim()
        val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "http://$trimmed"
        }

        val findings = mutableListOf<String>()
        var score = 0

        val parsed = try {
            URI(withScheme)
        } catch (_: Exception) {
            return LinkReport(
                url = trimmed,
                riskLevel = "HIGH",
                score = 80,
                findings = listOf("Invalid/malformed URL syntax"),
                summary = "Yeh link valid nahi dikh raha (suspicious format). Open na karein."
            )
        }

        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = parsed.host?.lowercase(Locale.ROOT).orEmpty()
        val full = withScheme.lowercase(Locale.ROOT)

        if (scheme == "http") {
            score += 20
            findings.add("Insecure HTTP (HTTPS nahi hai)")
        }
        if (withScheme.contains("@")) {
            score += 35
            findings.add("URL mein '@' redirect trick mila")
        }
        if (host.startsWith("xn--") || host.contains(".xn--")) {
            score += 30
            findings.add("Punycode look-alike domain (xn--)")
        }
        if (host.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))) {
            score += 40
            findings.add("Domain ki jagah raw IP address use hua hai")
        }

        val tld = host.substringAfterLast('.', "")
        if (tld in SUSPICIOUS_TLDS) {
            score += 25
            findings.add("High-risk TLD (.$tld)")
        }
        if (host in SHORTENERS) {
            score += 20
            findings.add("Shortened URL (asli destination chhupa hua hai)")
        }

        val subdomainCount = host.count { it == '.' }
        if (subdomainCount >= 3) {
            score += 15
            findings.add("Bahut zyada subdomains ($subdomainCount dots)")
        }

        val hitKeywords = PHISHING_KEYWORDS.filter { full.contains(it) }
        if (hitKeywords.isNotEmpty()) {
            score += (hitKeywords.size * 12).coerceAtMost(40)
            findings.add("Phishing/urgent keywords: ${hitKeywords.take(4).joinToString(", ")}")
        }

        if (trimmed.endsWith(".apk", ignoreCase = true) || full.contains(".apk?")) {
            score += 35
            findings.add("Direct APK download link — malware risk!")
        }

        val risk = when {
            score >= 55 -> "HIGH"
            score >= 25 -> "MEDIUM"
            else -> "LOW"
        }

        val summary = when (risk) {
            "HIGH" -> "⚠ HIGH RISK ($score/100)! Is link ko bilkul open na karein."
            "MEDIUM" -> "⚠ MEDIUM RISK ($score/100). Verify kiye bina OTP/login mat daalein."
            else -> "✅ LOW RISK ($score/100). Phir bhi kisi unknown sender ke link par savdhani rakhein."
        }

        return LinkReport(
            url = trimmed,
            riskLevel = risk,
            score = score.coerceAtMost(100),
            findings = findings.ifEmpty { listOf("Koi obvious phishing pattern nahi mila.") },
            summary = summary
        )
    }

    fun getPermissionOverview(context: Context): String {
        val acc = JarvisAccessibilityService.isReady()
        val overlay = Settings.canDrawOverlays(context)
        val storage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        val mic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val loc = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        fun badge(ok: Boolean) = if (ok) "ON" else "OFF"
        return buildString {
            append("Security & Permissions Audit:\n")
            append("• Accessibility: ${badge(acc)}\n")
            append("• Overlay Orb: ${badge(overlay)}\n")
            append("• All Files (/sdcard/): ${badge(storage)}\n")
            append("• Microphone: ${badge(mic)}\n")
            append("• Location (SOS): ${badge(loc)}\n")
            append("• Bluetooth Audio: ${badge(bt)}\n")
            append("• Notifications: ${badge(notif)}")
        }
    }

    fun triggerEmergencySos(context: Context, familyNumber: String): SosResult {
        val cleanNumber = familyNumber.filter { it.isDigit() || it == '+' }
        if (cleanNumber.isEmpty()) {
            return SosResult(
                ok = false,
                message = "Emergency number set nahi hai. ⚙ Settings mein 'Emergency SOS Number' save karein.",
                smsBody = ""
            )
        }

        val loc = getBestLastLocation(context)
        val locationText = if (loc != null) {
            val lat = String.format(Locale.US, "%.6f", loc.latitude)
            val lon = String.format(Locale.US, "%.6f", loc.longitude)
            "Location: https://maps.google.com/?q=$lat,$lon"
        } else {
            "Location: GPS unavailable (please call me immediately)"
        }

        val body = "EMERGENCY SOS! Mujhe madad chahiye. $locationText"
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$cleanNumber")).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(intent)
            SosResult(
                ok = true,
                message = "SOS SMS draft khol diya ($cleanNumber) — ${if (loc != null) "live GPS link included" else "GPS permission/fix missing"}. Bas Send dabayein!",
                smsBody = body
            )
        } catch (e: Exception) {
            SosResult(false, "SOS SMS open nahi hua: ${e.message}", body)
        }
    }

    private fun getBestLastLocation(context: Context): Location? {
        val hasFine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (hasFine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }

        var best: Location? = null
        for (p in providers) {
            val candidate = try {
                lm.getLastKnownLocation(p)
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            } ?: continue
            if (best == null || candidate.time > best.time) {
                best = candidate
            }
        }
        return best
    }
}
