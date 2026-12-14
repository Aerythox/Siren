package com.vertex.siren.model

/** Made-up Home data for step 1. Step 2 gets this from the server (Moe's people/devices/acks). */
data class Person(val name: String, val note: String, val ready: Boolean, val isMe: Boolean = false)

data class PastAlert(val level: Level, val title: String, val outcome: String)

object TestPeople {
    fun people(myPhoneReady: Boolean) = listOf(
        Person("You", if (myPhoneReady) "This phone" else "This phone · check failed", myPhoneReady, isMe = true),
        Person("Ana", "Shift lead · first to be alerted", true),
        Person("Ben", "No check-in for 5 h", false),
    )

    val recent = listOf(
        PastAlert(Level.CRITICAL, "Freezer 2 was too warm", "Acknowledged by Ana · back in range 09:20"),
        PastAlert(Level.AMBER, "Chiller 1 was getting warm", "Back in range 07:55"),
    )
}
