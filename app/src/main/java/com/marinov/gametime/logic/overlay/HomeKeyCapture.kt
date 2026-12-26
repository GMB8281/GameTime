package com.marinov.gametime.logic.overlay

/**
 * Ponte entre o diálogo "Definir botão Home" e o serviço de acessibilidade.
 * Enquanto [listener] != null, o serviço entrega a próxima tecla pressionada ao diálogo
 * (em vez de tratar como Home) e a consome.
 */
object HomeKeyCapture {
    @Volatile
    var listener: ((Int) -> Unit)? = null
}