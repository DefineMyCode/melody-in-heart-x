package cn.com.dcsgo.mihx.player

/** 同一播放会话的尾曲结束只能结算一次；重新起播后开启下一轮结算。 */
internal class TerminalPlaybackEndCoordinator {
    private var terminalEndHandled = false

    fun onPlaybackStarted() {
        terminalEndHandled = false
    }

    fun onTerminalEnd(action: () -> Unit): Boolean {
        if (terminalEndHandled) return false
        terminalEndHandled = true
        action()
        return true
    }
}
