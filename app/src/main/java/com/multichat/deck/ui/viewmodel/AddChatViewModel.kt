package com.multichat.deck.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.multichat.deck.MultiChatApp
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.contactToJid
import com.multichat.deck.data.model.normalizePhoneToJid
import com.multichat.deck.data.repo.ContactsHelper
import com.multichat.deck.data.repo.PhoneContactItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AddChatUiState(
    val selectedTab: Int = 0, // 0=WA, 1=Business, 2=Contacts, 3=Enter Number
    val searchQuery: String = "",
    val waChats: List<SeenChatEntity> = emptyList(),
    val waNotice: String? = null,
    val waLoading: Boolean = false,
    val w4bChats: List<SeenChatEntity> = emptyList(),
    val w4bNotice: String? = null,
    val w4bLoading: Boolean = false,
    val contacts: List<PhoneContactItem> = emptyList(),
    val hasContactsPermission: Boolean = false,
    val contactsTargetPkg: String = WhatsAppPackages.WHATSAPP,
    val manualCountryCode: String = "92",
    val manualPhoneNumber: String = "",
    val manualDisplayName: String = "",
    val manualTargetPkg: String = WhatsAppPackages.WHATSAPP,
    val selectedChatKeys: Set<String> = emptySet(),
    val selectedItemsMap: Map<String, SeenChatEntity> = emptyMap(),
    val existingDeckKeys: Set<String> = emptySet(),
    val addingInProgress: Boolean = false
)

class AddChatViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MultiChatApp
    private val repo = app.repository

    private val _uiState = MutableStateFlow(AddChatUiState())
    val uiState: StateFlow<AddChatUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repo.deckChatsFlow.collect { list ->
                _uiState.update { it.copy(existingDeckKeys = list.map { c -> c.chatKey }.toSet()) }
            }
        }
        refreshWhatsAppLists()
        refreshContacts()
    }

    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTab = index) }
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun refreshWhatsAppLists() {
        viewModelScope.launch {
            _uiState.update { it.copy(waLoading = true) }
            val res = repo.loadPickerChatsForPackage(WhatsAppPackages.WHATSAPP)
            _uiState.update {
                it.copy(
                    waChats = res.chats,
                    waNotice = res.diagnosticNotice,
                    waLoading = false
                )
            }
        }
        viewModelScope.launch {
            _uiState.update { it.copy(w4bLoading = true) }
            val res = repo.loadPickerChatsForPackage(WhatsAppPackages.WHATSAPP_BUSINESS)
            _uiState.update {
                it.copy(
                    w4bChats = res.chats,
                    w4bNotice = res.diagnosticNotice,
                    w4bLoading = false
                )
            }
        }
    }

    fun refreshContacts() {
        val granted = ContactsHelper.hasContactsPermission(app)
        _uiState.update { it.copy(hasContactsPermission = granted) }
        if (granted) {
            viewModelScope.launch {
                val list = ContactsHelper.loadPhoneContacts(app)
                _uiState.update { it.copy(contacts = list) }
            }
        }
    }

    fun setContactsTargetPkg(pkg: String) {
        _uiState.update { it.copy(contactsTargetPkg = pkg) }
    }

    fun toggleChatSelection(item: SeenChatEntity) {
        val current = _uiState.value
        if (item.chatKey in current.existingDeckKeys) return
        val nextKeys = current.selectedChatKeys.toMutableSet()
        val nextMap = current.selectedItemsMap.toMutableMap()
        if (nextKeys.contains(item.chatKey)) {
            nextKeys.remove(item.chatKey)
            nextMap.remove(item.chatKey)
        } else {
            nextKeys.add(item.chatKey)
            nextMap[item.chatKey] = item
        }
        _uiState.update { it.copy(selectedChatKeys = nextKeys, selectedItemsMap = nextMap) }
    }

    fun toggleContactSelection(contact: PhoneContactItem) {
        val st = _uiState.value
        val pkg = st.contactsTargetPkg
        val jid = contactToJid(st.manualCountryCode, contact.phoneNumber)
        val chatKey = buildChatKey(pkg, jid)
        val entity = SeenChatEntity(
            chatKey = chatKey,
            packageName = pkg,
            chatJid = jid,
            displayName = contact.displayName,
            isGroup = false,
            lastMessagePreview = contact.phoneNumber,
            lastTimestamp = System.currentTimeMillis(),
            source = "CONTACTS"
        )
        toggleChatSelection(entity)
    }

    fun deletePickerChat(item: SeenChatEntity) {
        _uiState.update { st ->
            st.copy(
                waChats = st.waChats.filterNot { it.chatKey == item.chatKey },
                w4bChats = st.w4bChats.filterNot { it.chatKey == item.chatKey },
                selectedChatKeys = st.selectedChatKeys - item.chatKey,
                selectedItemsMap = st.selectedItemsMap - item.chatKey
            )
        }
        viewModelScope.launch {
            repo.removePickerChat(item.chatKey)
        }
    }

    fun updateManualCountryCode(value: String) {
        _uiState.update { it.copy(manualCountryCode = value.filter { c -> c.isDigit() }.take(4)) }
    }

    fun updateManualPhone(value: String) {
        _uiState.update { it.copy(manualPhoneNumber = value.filter { c -> c.isDigit() || c == ' ' || c == '-' }) }
    }

    fun updateManualName(value: String) {
        _uiState.update { it.copy(manualDisplayName = value) }
    }

    fun setManualTargetPkg(pkg: String) {
        _uiState.update { it.copy(manualTargetPkg = pkg) }
    }

    fun addManualNumber(onComplete: () -> Unit) {
        val st = _uiState.value
        val digits = st.manualPhoneNumber.filter { it.isDigit() }
        if (digits.length < 6) return
        val jid = normalizePhoneToJid(st.manualCountryCode, digits)
        val chatKey = buildChatKey(st.manualTargetPkg, jid)
        val display = st.manualDisplayName.trim().ifBlank { "+${st.manualCountryCode}$digits" }
        val item = SeenChatEntity(
            chatKey = chatKey,
            packageName = st.manualTargetPkg,
            chatJid = jid,
            displayName = display,
            isGroup = false,
            lastMessagePreview = "Manual chat",
            lastTimestamp = System.currentTimeMillis(),
            source = "MANUAL"
        )
        viewModelScope.launch {
            _uiState.update { it.copy(addingInProgress = true) }
            repo.addChatsToDeck(listOf(item))
            _uiState.update {
                it.copy(
                    addingInProgress = false,
                    manualPhoneNumber = "",
                    manualDisplayName = ""
                )
            }
            onComplete()
        }
    }

    fun addSelectedChats(onComplete: () -> Unit) {
        val items = _uiState.value.selectedItemsMap.values.toList()
        if (items.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(addingInProgress = true) }
            repo.addChatsToDeck(items)
            _uiState.update {
                it.copy(
                    addingInProgress = false,
                    selectedChatKeys = emptySet(),
                    selectedItemsMap = emptyMap()
                )
            }
            onComplete()
        }
    }
}
