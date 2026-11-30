package com.uday.phoneai.service

import android.service.notification.NotificationListenerService

class PhoneNotificationListener : NotificationListenerService() {
    companion object { var instance: PhoneNotificationListener? = null; private set }
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { instance = null }
    fun readNotifications(): String {
        val items = activeNotifications?.takeLast(10)?.mapNotNull { item ->
            val title = item.notification.extras.getCharSequence("android.title")?.toString()
            val text = item.notification.extras.getCharSequence("android.text")?.toString()
            if (title.isNullOrBlank() && text.isNullOrBlank()) null else "${title.orEmpty()}: ${text.orEmpty()}"
        }.orEmpty()
        return if (items.isEmpty()) "No readable notifications right now." else items.joinToString(". ").take(2000)
    }
}
