package dev.droidpilot.agent

/** Pure-Kotlin policy logic (no Android types) so it is unit-testable on the JVM. */
enum class Category { READ, NORMAL, SENSITIVE, DESTRUCTIVE;
    val wire: String get() = name.lowercase()
    companion object {
        fun fromWire(s: String?): Category? = entries.firstOrNull { it.wire == s }
    }
}

enum class Decision { ALLOW, ASK, DENY }

object PolicyRules {
    /** Effective decision. Destructive actions can never be auto-allowed. */
    fun decide(category: Category, configured: Decision): Decision =
        if (category == Category.DESTRUCTIVE && configured == Decision.ALLOW) Decision.ASK else configured

    /** The device may raise a category but never lower the one declared by the relay or catalog. */
    fun max(a: Category, b: Category): Category = if (a.ordinal >= b.ordinal) a else b

    private val SENSITIVE_LABEL = Regex(
        "\\b(send|pay|payment|buy|purchase|order|checkout|place order|transfer|donate|subscribe|" +
            "delete|remove|erase|uninstall|install|update|confirm|approve|accept|allow|grant|submit|post|publish|" +
            "reply|call|dial|share|sign in|log ?in|log ?out|reset|factory|format|wipe|block|report)\\b",
        RegexOption.IGNORE_CASE
    )

    /** Packages where every interaction is treated as sensitive (payments, installers, system settings, permissions). */
    val SENSITIVE_PACKAGES = setOf(
        "com.android.settings", "com.samsung.android.settings",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.vending", "com.sec.android.app.samsungapps",
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm",
        "in.org.npci.upiapp", "com.samsung.android.spay", "com.google.android.apps.walletnfcrel",
        "com.android.systemui",
    )

    fun isSensitiveLabel(vararg labels: String?): Boolean =
        labels.any { !it.isNullOrBlank() && SENSITIVE_LABEL.containsMatchIn(it) }

    fun isSensitivePackage(pkg: String?): Boolean =
        pkg != null && (pkg in SENSITIVE_PACKAGES || pkg.contains("bank", ignoreCase = true) || pkg.contains("wallet", ignoreCase = true))
}
