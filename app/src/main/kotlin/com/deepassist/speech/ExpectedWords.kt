package com.deepassist.speech

import android.content.Context
import com.deepassist.data.CallLogStore

/**
 * Words the recognizer should expect: app names, and the names of the people the user talks to most.
 * Without them it writes "Tuğçe'ye" as "Türkçeye". They only steer the recognizer on the phone and are
 * never sent anywhere.
 */
object ExpectedWords {

    private val APPS = listOf("WhatsApp", "YouTube", "YouTube Music", "Google", "Instagram", "Spotify")

    /** The recognizer takes no more. */
    private const val MAX = 64
    private const val CALLS = 500

    fun load(context: Context): List<String> {
        val callers = CallLogStore.get(context).query(limit = CALLS).mapNotNull { it.contactName }
        return pick(callers)
    }

    /** [callers]: a contact name per call, newest first. */
    internal fun pick(callers: List<String>): List<String> {
        val byCalls = callers.groupingBy { it.trim() }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        // Word by word: "Zeynep" must also be expected when the contact is "Zeynep Kaya"
        val names = byCalls.flatMap { name -> name.split(' ', '-', '.', '(', ')').filter { it.length >= 3 && it.all(Char::isLetter) } }
        return (APPS + names).distinct().take(MAX)
    }
}
