package com.tgdrive.app.util

import java.text.DateFormat
import java.util.Date
import java.util.Locale

object FolderPath {
    const val MAX_LEN = 128 // Telegram's limit for a topic title

    /** "  a // b/ " -> "a/b". The root folder is the empty string. */
    fun normalize(raw: String): String {
        val joined = raw.split("/").map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")
        return if (joined.length > MAX_LEN) joined.substring(0, MAX_LEN).trimEnd('/', ' ') else joined
    }

    fun join(parent: String, child: String): String = normalize(if (parent.isEmpty()) child else "$parent/$child")

    fun leaf(path: String): String = path.substringAfterLast('/')

    fun parent(path: String): String = if (path.contains('/')) path.substringBeforeLast('/') else ""

    fun isSameOrInside(path: String, ancestor: String): Boolean =
        path == ancestor || path.startsWith("$ancestor/")
}

fun formatSize(bytes: Long): String {
    if (bytes < 0) return "?"
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var i = 0
    while (value >= 1024 && i < units.size - 1) {
        value /= 1024
        i++
    }
    return String.format(Locale.US, if (value >= 100) "%.0f %s" else "%.1f %s", value, units[i])
}

fun formatDate(ms: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

/** Turns Telethon / Python / IO errors into a sentence a person can act on. */
fun friendlyError(e: Throwable): String {
    val raw = e.message ?: e.toString()
    val rules = listOf(
        "PhoneNumberInvalid" to "That phone number isn't valid. Use the international format, e.g. +8801XXXXXXXXX.",
        "ApiIdInvalid" to "Telegram rejected that api_id / api_hash pair. Copy both again from my.telegram.org.",
        "PhoneCodeInvalid" to "That login code is wrong.",
        "PhoneCodeExpired" to "That login code expired. Go back and request a new one.",
        "PhoneCodeEmpty" to "Enter the login code Telegram sent you.",
        "PasswordHashInvalid" to "Wrong two-step verification password.",
        "FloodWait" to "Telegram asked the app to slow down. Try again in a few minutes.",
        "AuthKeyUnregistered" to "This session is no longer valid. Sign in again.",
        "SessionRevoked" to "This session was ended from another device. Sign in again.",
        "UserDeactivated" to "This Telegram account is deactivated.",
        "ChannelPrivate" to "The storage group is no longer accessible. Rebuild the index from Settings or sign in again.",
        "FileNotFoundError" to "That file no longer exists in Telegram.",
        "empty" to "The file is empty, and Telegram can't store empty files.",
        "ConnectionError" to "Couldn't reach Telegram. Check your internet connection.",
        "TimeoutError" to "Telegram didn't answer in time. Check your connection and try again.",
        "OSError" to "Network problem while talking to Telegram. Try again.",
    )
    for ((needle, text) in rules) {
        if (raw.contains(needle, ignoreCase = true)) return text
    }
    val trimmed = raw.lineSequence().firstOrNull()?.trim().orEmpty()
    return if (trimmed.length > 220) trimmed.substring(0, 220) + "…" else trimmed
}
