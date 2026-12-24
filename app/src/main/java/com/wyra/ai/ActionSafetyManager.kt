package com.wyra.ai

import java.util.Locale

object ActionSafetyManager {

    @Volatile
    var stopRequested = false
        private set

    private val allowedActions = setOf(
        "OPEN_APP",
        "CLICK_TEXT",
        "SMART_CLICK",
        "PLAY_FIRST",
        "PLAY_FIRST_RESULT",
        "PLAY_MEDIA",
        "TYPE_TEXT",
        "SCROLL",
        "WAIT",
        "GO_BACK",
        "HOME",
        "CALL_CONTACT",
        "TORCH_ON",
        "TORCH_OFF",
        "LOCAL_TIME",
        "LOCAL_BATTERY",
        "SEND_MESSAGE",
        "MAKE_CALL",
        "CHANGE_SETTINGS",
        "POST_STORY",
        "SEND_EMAIL",
        "SAVE_NOTE",
        "CLOSE_TAB"
    )

    private val confirmationActions = setOf(
        "SEND_MESSAGE",
        "CHANGE_SETTINGS",
        "POST_STORY",
        "SEND_EMAIL"
    )

    private fun normalize(action: String): String {
        return action.trim().uppercase(Locale.ROOT)
    }

    fun requestStop() {
        stopRequested = true
    }

    fun resetStop() {
        stopRequested = false
    }

    fun canPerformAction(): Boolean {
        return !stopRequested
    }

    fun isAllowedAction(action: String): Boolean {
        return normalize(action) in allowedActions
    }

    fun requiresConfirmation(action: String): Boolean {
        return normalize(action) in confirmationActions
    }

    fun isSafeToExecute(action: String): Boolean {
        val normalized = normalize(action)

        return canPerformAction() &&
            normalized in allowedActions &&
            normalized !in confirmationActions
    }

    fun getAllowedActions(): Set<String> {
        return allowedActions.toSet()
    }
}
