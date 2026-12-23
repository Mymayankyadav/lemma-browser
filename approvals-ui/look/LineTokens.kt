// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.content.res.Configuration

data class LineColour(val day: Int, val night: Int) {
    fun of(night: Boolean): Int = if (night) this.night else day

    fun of(context: Context): Int = of(
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
    )
}

object LineFill {
    val ground = LineColour(0xFFFFFFFF.toInt(), 0xFF0B2322.toInt())

    val sheet = LineColour(0xFFFFFFFF.toInt(), 0xFF163A37.toInt())

    val tint = LineColour(0xFFE3EBE1.toInt(), 0xFF1F4A46.toInt())

    val tint2 = LineColour(0xFFC9D8CC.toInt(), 0xFF24504B.toInt())

    val handle = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val band = LineColour(0xFFF1F5EE.toInt(), 0xFF163A37.toInt())

    val raised = LineColour(0xFF12312F.toInt(), 0xFF163A37.toInt())

    val bar = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val barDisc = LineColour(0xFF214340.toInt(), 0xFFDDE6DB.toInt())

    val chosen = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val button = LineColour(0xFF12312F.toInt(), 0xFFFFB21A.toInt())

    val fieldButton = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val fieldButtonLight = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    val marigold = LineColour(0xFFFFB21A.toInt(), 0xFFFFB21A.toInt())

    val claude = LineColour(0xFFFFB21A.toInt(), 0xFF4A3300.toInt())

    val marigoldPale = LineColour(0xFFFFF0CC.toInt(), 0xFF413317.toInt())

    val badge = LineColour(0xFFDDEFE4.toInt(), 0xFF0F4F3A.toInt())

    val mint = LineColour(0xFFDDEFE4.toInt(), 0xFF1B4430.toInt())

    val mintLabel = LineColour(0xFFDDEFE4.toInt(), 0xFFDDEFE4.toInt())

    val sea = LineColour(0xFF0E6F68.toInt(), 0xFF0A4F4A.toInt())

    val seaPale = LineColour(0xFFD9EEEA.toInt(), 0xFF17403B.toInt())

    val neel = LineColour(0xFF2F3FA8.toInt(), 0xFF1E2C7A.toInt())

    val neelPale = LineColour(0xFFE4E8FA.toInt(), 0xFF1B2C4D.toInt())

    val brick = LineColour(0xFFB0461B.toInt(), 0xFF7D3213.toInt())

    val brickPale = LineColour(0xFFF9E3D8.toInt(), 0xFF4D2E20.toInt())

    val leaf = LineColour(0xFF1B7F5A.toInt(), 0xFF154A35.toInt())

    val leafDisc = LineColour(0xFF1B7F5A.toInt(), 0xFF17664A.toInt())

    val switchOn = LineColour(0xFF1B7F5A.toInt(), 0xFF2E9A72.toInt())

    val switchOff = LineColour(0xFF8A9E95.toInt(), 0xFF5F8A80.toInt())

    val lotus = LineColour(0xFFF7C6CF.toInt(), 0xFF5A2A3A.toInt())

    val hibiscus = LineColour(0xFFC41E4A.toInt(), 0xFF8E1737.toInt())

    val alarm = LineColour(0xFFC41E4A.toInt(), 0xFFFF8DA3.toInt())

    val hibiscusPale = LineColour(0xFFFBE3E8.toInt(), 0xFF55252F.toInt())

    val ochre = LineColour(0xFF7A5200.toInt(), 0xFF47420C.toInt())

    val ochrePale = LineColour(0xFFEEE7D0.toInt(), 0xFF35341C.toInt())

    val plum = LineColour(0xFF8A2C5A.toInt(), 0xFF631E3F.toInt())

    val plumPale = LineColour(0xFFF4E0EA.toInt(), 0xFF472A3C.toInt())

    val violet = LineColour(0xFF5B3F96.toInt(), 0xFF402C6C.toInt())

    val violetPale = LineColour(0xFFECE5F8.toInt(), 0xFF37294D.toInt())

    val violetLabel = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    val privateGround = LineColour(0xFF160D22.toInt(), 0xFF160D22.toInt())

    val privateBar = LineColour(0xFF241736.toInt(), 0xFF241736.toInt())

    val privateBarDisc = LineColour(0xFF33264A.toInt(), 0xFF33264A.toInt())

    val barFace = LineColour(0xFFE3EBE1.toInt(), 0xFFFFFFFF.toInt())

    val bubbleFace = LineColour(0xFFFFFFFF.toInt(), 0xFFE3EBE1.toInt())

    val privateRaised = LineColour(0xFF33264A.toInt(), 0xFF33264A.toInt())

    val privateLight = LineColour(0xFFCDB8F2.toInt(), 0xFFCDB8F2.toInt())

    val scrim = LineColour(0xFF0B2322.toInt(), 0xFF0B2322.toInt())

    val picture = LineColour(0xFFEEF1F0.toInt(), 0xFFEEF1F0.toInt())

    val personalButton = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    val paper = LineColour(0xFFF6F1E2.toInt(), 0xFF1D2A29.toInt())

    val inkSea = LineColour(0xFF4FB6A9.toInt(), 0xFF4FB6A9.toInt())

    val track = LineColour(0xFF4D6F69.toInt(), 0xFF4D6F69.toInt())

    val fileGround = LineColour(0xFF5C6E6B.toInt(), 0xFF2A3735.toInt())

    val handleDark = LineColour(0xFFA9C0B8.toInt(), 0xFFA9C0B8.toInt())

    val film = LineColour(0xFF000000.toInt(), 0xFF000000.toInt())

    val filmDark = LineColour(0xFF2B3D3B.toInt(), 0xFF2B3D3B.toInt())

    val raisedDisc = LineColour(0xFF1F4A46.toInt(), 0xFF24504B.toInt())

    val raisedSeg = LineColour(0xFF163A37.toInt(), 0xFF163A37.toInt())

    val raisedBox = LineColour(0xFF22433E.toInt(), 0xFF24504B.toInt())

    val dotGrey = LineColour(0xFF8FA79B.toInt(), 0xFF8FA79B.toInt())

    val dotLeaf = LineColour(0xFF1B7F5A.toInt(), 0xFF8BCFAD.toInt())

    val chartLeaf = LineColour(0xFF1B7F5A.toInt(), 0xFF8BCFAD.toInt())

    val chartBrick = LineColour(0xFFB0461B.toInt(), 0xFFFFA47C.toInt())

    val chartSea = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    val chartNeel = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    val chartStone = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val tileOff = LineColour(0xFF5C736E.toInt(), 0xFF5C736E.toInt())

    val desk = LineColour(0xFF2A5B57.toInt(), 0xFF1F4A46.toInt())

    val camera = LineColour(0xFF2A3B39.toInt(), 0xFF2A3B39.toInt())

    val raisedField = LineColour(0xFF234A46.toInt(), 0xFF24504B.toInt())

    val privateTile = LineColour(0xFF2C1D45.toInt(), 0xFF2C1D45.toInt())

    val privateBubble = LineColour(0xFF38275A.toInt(), 0xFF38275A.toInt())

    val knob = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    val progress = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    val slider = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val progressNeel = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    val privateButton = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    val bubble = LineColour(0xFFF2F6EC.toInt(), 0xFF0B2322.toInt())

    val bubbleDisc = LineColour(0xFFE0E9DE.toInt(), 0xFF1F4A46.toInt())
}

object LineWords {
    val words = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val quiet = LineColour(0xFF4C6560.toInt(), 0xFFA9C0B8.toInt())

    val grip = LineColour(0xFF5C736E.toInt(), 0xFFA9C0B8.toInt())

    val white = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    val light = LineColour(0xFFF2F6EC.toInt(), 0xFFF2F6EC.toInt())

    val lightQuiet = LineColour(0xFFC5D5CD.toInt(), 0xFFA9C0B8.toInt())

    val gold = LineColour(0xFFFFB21A.toInt(), 0xFFFFB21A.toInt())

    val barWords = LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt())

    val barHint = LineColour(0xFFC5D5CD.toInt(), 0xFF3E5F59.toInt())

    val barMark = LineColour(0xFFFFB21A.toInt(), 0xFFC41E4A.toInt())

    val buttonWords = LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt())

    val onGold = LineColour(0xFF12312F.toInt(), 0xFF12312F.toInt())

    val claudeWords = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val badgeWords = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    val mintWords = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    val mintLabelWords = LineColour(0xFF0F4F3A.toInt(), 0xFF0F4F3A.toInt())

    val alarmWords = LineColour(0xFFC41E4A.toInt(), 0xFFFF8DA3.toInt())

    val stepNextDark = LineColour(0xFF5F8A80.toInt(), 0xFF7FA69B.toInt())

    val raisedAlarm = LineColour(0xFFF5A3B5.toInt(), 0xFFFF8DA3.toInt())

    val paperWords = LineColour(0xFF3B3222.toInt(), 0xFF3B3222.toInt())

    val stepNext = LineColour(0xFF8A5E00.toInt(), 0xFFC2964A.toInt())

    val stepNextSea = LineColour(0xFFB5D8D3.toInt(), 0xFF8DBBB4.toInt())

    val stepNextLeaf = LineColour(0xFFCFE8DC.toInt(), 0xFF8FBAA2.toInt())

    val stepNextLight = LineColour(0xFFFFD5DE.toInt(), 0xFFFFD5DE.toInt())

    val claudeMark = LineColour(0xFF12312F.toInt(), 0xFFFFB21A.toInt())

    val loopDot = LineColour(0xFFC41E4A.toInt(), 0xFFFFB21A.toInt())

    val violetWords = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    val seaWords = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    val neelWords = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    val brickWords = LineColour(0xFFB0461B.toInt(), 0xFFFFA47C.toInt())

    val leafWords = LineColour(0xFF1B7F5A.toInt(), 0xFF8BCFAD.toInt())

    val privateWords = LineColour(0xFFF1EAFB.toInt(), 0xFFF1EAFB.toInt())

    val privateQuiet = LineColour(0xFFDDD0F2.toInt(), 0xFFDDD0F2.toInt())

    val privateMark = LineColour(0xFFCDB8F2.toInt(), 0xFFCDB8F2.toInt())

    val onPrivateLight = LineColour(0xFF241736.toInt(), 0xFF241736.toInt())

    val personalButtonWords = LineColour(0xFFFFFFFF.toInt(), 0xFF0F4F3A.toInt())

    val paperQuiet = LineColour(0xFF4C5A4E.toInt(), 0xFFA9B8AE.toInt())

    val violetPaleWords = LineColour(0xFF33205C.toInt(), 0xFFE4D8F7.toInt())

    val violetPaleQuiet = LineColour(0xFF4B3578.toInt(), 0xFFCDB8F2.toInt())

    val violetLabelWords = LineColour(0xFFFFFFFF.toInt(), 0xFF241736.toInt())

    val neelQuiet = LineColour(0xFFC9D0F6.toInt(), 0xFFC9D0F6.toInt())

    val raisedQuiet = LineColour(0xFFA9C0B8.toInt(), 0xFFA9C0B8.toInt())

    val raisedFaint = LineColour(0xFF4D6F69.toInt(), 0xFF4D6F69.toInt())

    val lotusQuiet = LineColour(0xFF8A5A66.toInt(), 0xFFE3B3BF.toInt())

    val dotQuiet = LineColour(0xFF8FA79B.toInt(), 0xFF5F8A80.toInt())

    val seaQuiet = LineColour(0xFFD9EEEA.toInt(), 0xFFD9EEEA.toInt())

    val privateMint = LineColour(0xFFBFE6D0.toInt(), 0xFFBFE6D0.toInt())

    val knobOn = LineColour(0xFF1B7F5A.toInt(), 0xFF17664A.toInt())

    val knobOff = LineColour(0xFF5C736E.toInt(), 0xFF5C736E.toInt())

    val buttonGold = LineColour(0xFFFFB21A.toInt(), 0xFF12312F.toInt())

    val privateButtonWords = LineColour(0xFFFFFFFF.toInt(), 0xFF241736.toInt())

    val bubbleWords = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val bubbleHint = LineColour(0xFF4C6560.toInt(), 0xFFA9C0B8.toInt())
}

object LineEdge {
    val line = LineColour(0xFFD9E2D9.toInt(), 0xFF24504B.toInt())

    val outline = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val chosenEdge = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val chipEdge = LineColour(0xFF8FA79B.toInt(), 0xFF4D7D75.toInt())

    val fieldEdge = LineColour(0xFF6F8A80.toInt(), 0xFF4D7D75.toInt())

    val alarmEdge = LineColour(0xFFC41E4A.toInt(), 0xFFFF8DA3.toInt())

    val violetEdge = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    val seaEdge = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    val neelEdge = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    val gapLine = LineColour(0xFFFFFFFF.toInt(), 0xFF0B2322.toInt())

    val goldEdge = LineColour(0xFFFFB21A.toInt(), 0xFFFFB21A.toInt())

    val claudeEdge = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    val whiteEdge = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    val privateLine = LineColour(0xFF33264A.toInt(), 0xFF33264A.toInt())

    val privateEdge = LineColour(0xFFF1EAFB.toInt(), 0xFFF1EAFB.toInt())

    val barEdge = LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt())

    val privateBarEdge = LineColour(0xFFF2F6EC.toInt(), 0xFFF2F6EC.toInt())

    val leafEdge = LineColour(0xFF1B7F5A.toInt(), 0xFF17664A.toInt())

    val violetPaleEdge = LineColour(0xFF33205C.toInt(), 0xFFCDB8F2.toInt())

    val violetPaleLine = LineColour(0xFFCDBCEB.toInt(), 0xFF54426F.toInt())

    val mintLine = LineColour(0xFFAED3BE.toInt(), 0xFF3A6B52.toInt())

    val mintEdge = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    val seaLine = LineColour(0xFF5FA8A1.toInt(), 0xFF3E7F79.toInt())

    val seaChipEdge = LineColour(0xFFA8D5CF.toInt(), 0xFFA8D5CF.toInt())

    val hibiscusLine = LineColour(0xFFE0899C.toInt(), 0xFFC46C82.toInt())

    val bandLine = LineColour(0xFFF1F5EE.toInt(), 0xFF163A37.toInt())

    val tintLine = LineColour(0xFFA9BDB2.toInt(), 0xFF4D7D75.toInt())

    val raisedChipEdge = LineColour(0xFFA9C0B8.toInt(), 0xFFA9C0B8.toInt())

    val raisedLine = LineColour(0xFF35554F.toInt(), 0xFF2F5C57.toInt())

    val quietEdge = LineColour(0xFF4C6560.toInt(), 0xFFA9C0B8.toInt())

    val raisedEdge = LineColour(0xFF8FB0A8.toInt(), 0xFF8FB0A8.toInt())

    val swatchEdge = LineColour(0xFFFFFFFF.toInt(), 0xFFA9C0B8.toInt())
}

enum class Assistant(
    val colour: LineColour, val mark: LineColour, val arrow: LineColour, val near: LineColour, val nearMark: LineColour,
) {
    CLAUDE(LineColour(0xFFD17050.toInt(), 0xFFD97757.toInt()),
        LineColour(0xFFFFFFFF.toInt(), 0xFF0B2322.toInt()),
        LineColour(0xFFFFFFFF.toInt(), 0xFF0B2322.toInt()),
        LineColour(0xFFD97757.toInt(), 0xFFD17050.toInt()),
        LineColour(0xFF0B2322.toInt(), 0xFFFFFFFF.toInt())),
    CHATGPT(LineColour(0xFF0D0D0D.toInt(), 0xFFFFFFFF.toInt()),
        LineColour(0xFFFFFFFF.toInt(), 0xFF0D0D0D.toInt()),
        LineColour(0xFFFFFFFF.toInt(), 0xFF0D0D0D.toInt()),
        LineColour(0xFFFFFFFF.toInt(), 0xFF0D0D0D.toInt()),
        LineColour(0xFF0D0D0D.toInt(), 0xFFFFFFFF.toInt())),
    OTHER(LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt()),
        LineColour(0xFFFFB21A.toInt(), 0xFFC41E4A.toInt()),
        LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt()),
        LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt()),
        LineColour(0xFFFFB21A.toInt(), 0xFFC41E4A.toInt()));
}
