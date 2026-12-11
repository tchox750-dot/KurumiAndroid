package com.kurumi.assistant

import android.content.Context
import android.provider.ContactsContract

/** Reads contacts locally on the device. No contact data is sent to a server. */
class PhoneController(private val context: Context) {
    data class Contact(val name: String, val number: String, val label: String)

    sealed class LookupResult {
        data class Found(val contact: Contact) : LookupResult()
        data class Multiple(val contacts: List<Contact>) : LookupResult()
        data object NotFound : LookupResult()
        data object Unavailable : LookupResult()
    }

    fun findContact(requestedName: String, labelHint: String? = null): LookupResult {
        val contacts = readContacts() ?: return LookupResult.Unavailable
        return rank(contacts, requestedName, labelHint)
    }

    fun rank(
        contacts: List<Contact>,
        requestedName: String,
        labelHint: String? = null,
    ): LookupResult {
        val query = ContactMatch.prepareQuery(requestedName)
        if (query.isBlank()) return LookupResult.NotFound

        val distinct = contacts
            .filter { it.name.isNotBlank() && it.number.isNotBlank() }
            .distinctBy { ContactMatch.normalize(it.name) + "|" + ContactMatch.digits(it.number) }

        val ranked = distinct.map { it to ContactMatch.nameTier(ContactMatch.normalize(it.name), query) }
            .filter { it.second > 0 }
        if (ranked.isEmpty()) return LookupResult.NotFound

        val best = ranked.maxOf { it.second }
        var matches = ranked.filter { it.second == best }.map { it.first }
        if (!labelHint.isNullOrBlank()) {
            val hint = ContactMatch.canonicalHint(labelHint)
            val narrowed = matches.filter { ContactMatch.canonicalHint(it.label) == hint }
            if (narrowed.isNotEmpty()) matches = narrowed
        }
        matches = matches.sortedWith(compareBy({ ContactMatch.normalize(it.name) }, { it.number }))
        return when (matches.size) {
            0 -> LookupResult.NotFound
            1 -> LookupResult.Found(matches.first())
            else -> LookupResult.Multiple(matches.take(6))
        }
    }

    private fun readContacts(): List<Contact>? {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
        )
        return try {
            val cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC",
            ) ?: return null

            cursor.use { rows ->
                val nameIndex = rows.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numberIndex = rows.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIndex = rows.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIndex = rows.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                if (nameIndex < 0 || numberIndex < 0) return null

                val found = mutableListOf<Contact>()
                while (rows.moveToNext()) {
                    val name = rows.getString(nameIndex)?.trim().orEmpty()
                    val number = rows.getString(numberIndex)?.trim().orEmpty()
                    val type = if (typeIndex >= 0) rows.getInt(typeIndex) else 0
                    val custom = if (labelIndex >= 0) rows.getString(labelIndex) else null
                    if (name.isNotBlank() && number.isNotBlank()) {
                        found.add(Contact(name, number, typeLabel(type, custom)))
                    }
                }
                found
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun typeLabel(type: Int, custom: String?): String {
        return when (type) {
            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "Celular"
            ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "Casa"
            ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "Trabalho"
            ContactsContract.CommonDataKinds.Phone.TYPE_MAIN -> "Principal"
            ContactsContract.CommonDataKinds.Phone.TYPE_FAX_WORK,
            ContactsContract.CommonDataKinds.Phone.TYPE_FAX_HOME -> "Fax"
            ContactsContract.CommonDataKinds.Phone.TYPE_CUSTOM -> custom?.takeIf { it.isNotBlank() } ?: "Outro"
            ContactsContract.CommonDataKinds.Phone.TYPE_OTHER -> "Outro"
            else -> custom?.takeIf { it.isNotBlank() }.orEmpty()
        }
    }
}
