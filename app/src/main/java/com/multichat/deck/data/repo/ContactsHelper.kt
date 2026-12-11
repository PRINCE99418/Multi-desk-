package com.multichat.deck.data.repo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PhoneContactItem(
    val id: String,
    val displayName: String,
    val phoneNumber: String
)

object ContactsHelper {
    fun hasContactsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun loadPhoneContacts(context: Context): List<PhoneContactItem> = withContext(Dispatchers.IO) {
        if (!hasContactsPermission(context)) return@withContext emptyList()
        val seen = linkedSetOf<String>()
        val result = mutableListOf<PhoneContactItem>()
        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone._ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                val idIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone._ID)
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (c.moveToNext()) {
                    val id = if (idIdx >= 0) c.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else ""
                    val num = if (numIdx >= 0) c.getString(numIdx).orEmpty() else ""
                    val normalized = num.filter { it.isDigit() }
                    if (normalized.length >= 6 && seen.add("$name:$normalized")) {
                        result.add(PhoneContactItem(id, name.ifBlank { num }, num))
                    }
                }
            }
        }
        result
    }
}
