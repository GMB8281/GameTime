package com.marinov.gametime.logic.overlay

import android.view.KeyEvent

/** Definições do botão Home do controle (padrão + nomes amigáveis + teclas proibidas). */
object HomeKeys {
    /** KEYCODE_BUTTON_MODE (110): botão Guide/PS/Xbox na maioria dos controles. */
    const val DEFAULT = KeyEvent.KEYCODE_BUTTON_MODE

    /** Slot usado quando ainda não há controle selecionado (fallback global). */
    const val FALLBACK_SLOT = "*"

    fun displayName(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_MODE -> "Home / Guide (MODE)"
        KeyEvent.KEYCODE_HOME -> "Home"
        KeyEvent.KEYCODE_BUTTON_A -> "A"
        KeyEvent.KEYCODE_BUTTON_B -> "B"
        KeyEvent.KEYCODE_BUTTON_X -> "X"
        KeyEvent.KEYCODE_BUTTON_Y -> "Y"
        KeyEvent.KEYCODE_BUTTON_L1 -> "L1"
        KeyEvent.KEYCODE_BUTTON_R1 -> "R1"
        KeyEvent.KEYCODE_BUTTON_L2 -> "L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "R2"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "Analógico L3"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "Analógico R3"
        KeyEvent.KEYCODE_BUTTON_START -> "Start"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Select"
        KeyEvent.KEYCODE_DPAD_UP -> "D-pad ↑"
        KeyEvent.KEYCODE_DPAD_DOWN -> "D-pad ↓"
        KeyEvent.KEYCODE_DPAD_LEFT -> "D-pad ←"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "D-pad →"
        KeyEvent.KEYCODE_DPAD_CENTER -> "D-pad centro"
        KeyEvent.KEYCODE_ENTER -> "Enter"
        else -> KeyEvent.keyCodeToString(keyCode)
            .removePrefix("KEYCODE_")
            .replace('_', ' ')
    }

    /** Teclas que nunca podem virar Home (segurança do sistema / cancelamento do diálogo). */
    fun isCapturable(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_UNKNOWN,
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_SLEEP,
        KeyEvent.KEYCODE_WAKEUP -> false
        else -> true
    }
}