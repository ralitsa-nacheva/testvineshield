package com.rncoding.testvineshield.core.domain.backup

/** Same exact UTF-8/scalar-value rules for the form and the cipher; never normalize/trim. */
object BackupPassphrasePolicy {
    fun isValid(password: CharArray, creating: Boolean): Boolean {
        if (password.isEmpty() || password.size > 1024 || password.all { it.isWhitespace() }) return false
        var points = 0
        var index = 0
        while (index < password.size) {
            val char = password[index++]
            if (char.isHighSurrogate()) {
                if (index >= password.size || !password[index++].isLowSurrogate()) return false
            } else if (char.isLowSurrogate()) return false
            points++
        }
        val utf8 = password.concatToString().encodeToByteArray()
        try { return utf8.size <= 1024 && (!creating || points >= 12) }
        finally { utf8.fill(0) }
    }
}
