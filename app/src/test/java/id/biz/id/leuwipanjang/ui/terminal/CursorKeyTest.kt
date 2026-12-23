package id.biz.id.leuwipanjang.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class CursorKeyTest {

    @Test
    fun plainEndAndHome() {
        assertEquals("\u001B[F", TerminalInputView.cursorKey('F', applicationMode = false))
        assertEquals("\u001B[H", TerminalInputView.cursorKey('H', applicationMode = false))
    }

    @Test
    fun applicationModeUsesSs3() {
        assertEquals("\u001BOF", TerminalInputView.cursorKey('F', applicationMode = true))
    }

    @Test
    fun modifiersUseXtermParameter() {
        assertEquals("\u001B[1;5F", TerminalInputView.cursorKey('F', false, ctrl = true))
        assertEquals("\u001B[1;5H", TerminalInputView.cursorKey('H', true, ctrl = true))
        assertEquals("\u001B[1;3F", TerminalInputView.cursorKey('F', false, alt = true))
        assertEquals("\u001B[1;2F", TerminalInputView.cursorKey('F', false, shift = true))
        assertEquals("\u001B[1;6F", TerminalInputView.cursorKey('F', false, shift = true, ctrl = true))
    }
}
