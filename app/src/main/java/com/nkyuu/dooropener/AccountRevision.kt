package com.nkyuu.dooropener

/** Serializes snapshot capture, password login commits and conditional writes. */
internal class AccountRevision {
    // Identity keeps a pending callback's revision unique for its entire lifetime.
    class Token
    private var current = Token()

    @Synchronized
    fun <T> capture(load: () -> T): Pair<T, Token> = load() to current

    @Synchronized
    fun commitLogin(save: () -> Unit): Token {
        val next = Token()
        save()
        current = next
        return next
    }

    @Synchronized
    fun runIfCurrent(revision: Token, write: () -> Unit): Boolean {
        if (revision !== current) return false
        write()
        return true
    }
}
