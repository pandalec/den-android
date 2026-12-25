package de.pandale.den.android.core

interface StdinWorkspaceTransport : WorkspaceTransport {
    suspend fun exec(command: String, stdin: ByteArray): CommandResult
}
