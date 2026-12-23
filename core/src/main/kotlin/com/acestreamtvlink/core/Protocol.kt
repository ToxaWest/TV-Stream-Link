package com.acestreamtvlink.core

object Protocol {
    const val PORT = 8765
    const val SERVICE_TYPE = "_acestream-tv-link._tcp."
    const val HEALTH = "/health"
    const val PLAY = "/play"
    const val OPEN = "/open"
    /** HTTP status: Android on the TV does not let the receiver open windows. */
    const val NOT_ALLOWED = 409
}
