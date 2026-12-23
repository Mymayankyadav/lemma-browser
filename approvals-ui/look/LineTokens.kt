// SPDX-License-Identifier: MPL-2.0
// Generated from the colour table of the visual plan (tokens.json, tools/export.py). Change the table, not this file.
package org.lemma.browser.approvals.look

import android.content.Context
import android.content.res.Configuration

/** One colour by day and at night, ARGB. */
data class LineColour(val day: Int, val night: Int) {
    fun of(night: Boolean): Int = if (night) this.night else day

    fun of(context: Context): Int = of(
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
    )
}

/** Grounds. The name in a box file under "fill". */
object LineFill {
    /** The ground of every own screen, and the strip under the bar. */
    val ground = LineColour(0xFFFFFFFF.toInt(), 0xFF0B2322.toInt())

    /** A sheet that rises from below. */
    val sheet = LineColour(0xFFFFFFFF.toInt(), 0xFF163A37.toInt())

    /** Quiet fill: discs, tiles, quiet buttons. */
    val tint = LineColour(0xFFE3EBE1.toInt(), 0xFF1F4A46.toInt())

    /** Stronger quiet fill, pressed. */
    val tint2 = LineColour(0xFFC9D8CC.toInt(), 0xFF24504B.toInt())

    /** The handle at the top of a sheet, at 32%. */
    val handle = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** A pale band across the screen. */
    val band = LineColour(0xFFF1F5EE.toInt(), 0xFF163A37.toInt())

    /** A dark heading that fills the top of a screen. */
    val raised = LineColour(0xFF12312F.toInt(), 0xFF163A37.toInt())

    /** The one bar. */
    val bar = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The quiet disc behind a sign in the row of the open bar, and the pill of a page put aside. */
    val barDisc = LineColour(0xFF214340.toInt(), 0xFFDDE6DB.toInt())

    /** The chosen one of several: chip, segment, answer. */
    val chosen = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The first button on the ground or on a sheet. */
    val button = LineColour(0xFF12312F.toInt(), 0xFFFFB21A.toInt())

    /** The first button on a coloured field, and Stop in Claude's heading. */
    val fieldButton = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The first button on a hibiscus, sea, leaf or neel field. */
    val fieldButtonLight = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    /** Small gold parts: the now dot, gold buttons, the line around Claude's page. */
    val marigold = LineColour(0xFFFFB21A.toInt(), 0xFFFFB21A.toInt())

    /** The ground of Claude's strip and heading while it works. */
    val claude = LineColour(0xFFFFB21A.toInt(), 0xFF4A3300.toInt())

    /** Quiet gold ground. */
    val marigoldPale = LineColour(0xFFFFF0CC.toInt(), 0xFF413317.toInt())

    /** The round Personal mark in the bar. */
    val badge = LineColour(0xFFDDEFE4.toInt(), 0xFF0F4F3A.toInt())

    /** Personal, and what is done, as a quiet ground. */
    val mint = LineColour(0xFFDDEFE4.toInt(), 0xFF1B4430.toInt())

    /** The Personal label on a coloured field. */
    val mintLabel = LineColour(0xFFDDEFE4.toInt(), 0xFFDDEFE4.toInt())

    /** Heading of a page or of a sea group. */
    val sea = LineColour(0xFF0E6F68.toInt(), 0xFF0A4F4A.toInt())

    /** Pages of a sea group. */
    val seaPale = LineColour(0xFFD9EEEA.toInt(), 0xFF17403B.toInt())

    /** Heading of a neel group. */
    val neel = LineColour(0xFF2F3FA8.toInt(), 0xFF1E2C7A.toInt())

    /** Files, and pages of a neel group. */
    val neelPale = LineColour(0xFFE4E8FA.toInt(), 0xFF1B2C4D.toInt())

    /** Heading of a brick group. */
    val brick = LineColour(0xFFB0461B.toInt(), 0xFF7D3213.toInt())

    /** Pages of a brick group. */
    val brickPale = LineColour(0xFFF9E3D8.toInt(), 0xFF4D2E20.toInt())

    /** Heading of a leaf group, a large done ground. */
    val leaf = LineColour(0xFF1B7F5A.toInt(), 0xFF154A35.toInt())

    /** A round done mark. */
    val leafDisc = LineColour(0xFF1B7F5A.toInt(), 0xFF17664A.toInt())

    /** A switch that is on. */
    val switchOn = LineColour(0xFF1B7F5A.toInt(), 0xFF2E9A72.toInt())

    /** A switch that is off. */
    val switchOff = LineColour(0xFF8A9E95.toInt(), 0xFF5F8A80.toInt())

    /** A lotus page or disc. */
    val lotus = LineColour(0xFFF7C6CF.toInt(), 0xFF5A2A3A.toInt())

    /** A large ground that needs you. */
    val hibiscus = LineColour(0xFFC41E4A.toInt(), 0xFF8E1737.toInt())

    /** A small dot that calls you. */
    val alarm = LineColour(0xFFC41E4A.toInt(), 0xFFFF8DA3.toInt())

    /** Quiet ground for closing and deleting. */
    val hibiscusPale = LineColour(0xFFFBE3E8.toInt(), 0xFF55252F.toInt())

    /** Heading of an ochre group: towards olive, so that it is never taken for Claude. */
    val ochre = LineColour(0xFF7A5200.toInt(), 0xFF47420C.toInt())

    /** Pages of an ochre group. */
    val ochrePale = LineColour(0xFFEEE7D0.toInt(), 0xFF35341C.toInt())

    /** Heading of a plum group. */
    val plum = LineColour(0xFF8A2C5A.toInt(), 0xFF631E3F.toInt())

    /** Pages of a plum group. */
    val plumPale = LineColour(0xFFF4E0EA.toInt(), 0xFF472A3C.toInt())

    /** A private page, label or button on a personal screen. */
    val violet = LineColour(0xFF5B3F96.toInt(), 0xFF402C6C.toInt())

    /** Quiet private ground. */
    val violetPale = LineColour(0xFFECE5F8.toInt(), 0xFF37294D.toInt())

    /** The Private label on a coloured field. */
    val violetLabel = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    /** Ground of every private screen, day and night. */
    val privateGround = LineColour(0xFF160D22.toInt(), 0xFF160D22.toInt())

    /** The bar on a private page, day and night. */
    val privateBar = LineColour(0xFF241736.toInt(), 0xFF241736.toInt())

    /** The quiet disc in the row of the open private bar. */
    val privateBarDisc = LineColour(0xFF33264A.toInt(), 0xFF33264A.toInt())

    /** The round face of a page put aside, in the row of the open bar, with the letter in on-gold. */
    val barFace = LineColour(0xFFE3EBE1.toInt(), 0xFFFFFFFF.toInt())

    /** The same face in the row of the open bubble. */
    val bubbleFace = LineColour(0xFFFFFFFF.toInt(), 0xFFE3EBE1.toInt())

    /** A tile or a field on a private screen. */
    val privateRaised = LineColour(0xFF33264A.toInt(), 0xFF33264A.toInt())

    /** Chosen or first button in Private. */
    val privateLight = LineColour(0xFFCDB8F2.toInt(), 0xFFCDB8F2.toInt())

    /** The shade over the page behind a sheet: 0.5 by day and 0.72 at night. Behind Claude's sheet 0.42 and 0.6, so that you can still read the page it talks about. */
    val scrim = LineColour(0xFF0B2322.toInt(), 0xFF0B2322.toInt())

    /** The frame around a cut-out of the site. */
    val picture = LineColour(0xFFEEF1F0.toInt(), 0xFFEEF1F0.toInt())

    /** The button that acts with your own sign-in. */
    val personalButton = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    /** The ground of the reading view. */
    val paper = LineColour(0xFFF6F1E2.toInt(), 0xFF1D2A29.toInt())

    /** The sea ink of the pen, day and night. */
    val inkSea = LineColour(0xFF4FB6A9.toInt(), 0xFF4FB6A9.toInt())

    /** The part of a slider still to come, on a dark panel. */
    val track = LineColour(0xFF4D6F69.toInt(), 0xFF4D6F69.toInt())

    /** The table a file lies on. */
    val fileGround = LineColour(0xFF5C6E6B.toInt(), 0xFF2A3735.toInt())

    /** The handle on a dark panel. */
    val handleDark = LineColour(0xFFA9C0B8.toInt(), 0xFFA9C0B8.toInt())

    /** The ground of a video. */
    val film = LineColour(0xFF000000.toInt(), 0xFF000000.toInt())

    /** A picture from a video that has not arrived. */
    val filmDark = LineColour(0xFF2B3D3B.toInt(), 0xFF2B3D3B.toInt())

    /** A round sign on a dark sheet. */
    val raisedDisc = LineColour(0xFF1F4A46.toInt(), 0xFF24504B.toInt())

    /** The ground of a choice of three on a dark page. */
    val raisedSeg = LineColour(0xFF163A37.toInt(), 0xFF163A37.toInt())

    /** A box with words on the pen’s panel. */
    val raisedBox = LineColour(0xFF22433E.toInt(), 0xFF24504B.toInt())

    /** A round dot: may stay empty. */
    val dotGrey = LineColour(0xFF8FA79B.toInt(), 0xFF8FA79B.toInt())

    /** A round dot: Lemma has it. */
    val dotLeaf = LineColour(0xFF1B7F5A.toInt(), 0xFF8BCFAD.toInt())

    /** A bar in a chart, leaf. */
    val chartLeaf = LineColour(0xFF1B7F5A.toInt(), 0xFF8BCFAD.toInt())

    /** A bar in a chart, brick. */
    val chartBrick = LineColour(0xFFB0461B.toInt(), 0xFFFFA47C.toInt())

    /** A bar in a chart, sea. */
    val chartSea = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    /** A bar in a chart, neel. */
    val chartNeel = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    /** A bar in a chart, stone. */
    val chartStone = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The tile of a file that does not fit. */
    val tileOff = LineColour(0xFF5C736E.toInt(), 0xFF5C736E.toInt())

    /** The desk behind two windows on a computer. */
    val desk = LineColour(0xFF2A5B57.toInt(), 0xFF1F4A46.toInt())

    /** The ground of the camera before its picture comes. */
    val camera = LineColour(0xFF2A3B39.toInt(), 0xFF2A3B39.toInt())

    /** The address on the tablet's dark bar. */
    val raisedField = LineColour(0xFF234A46.toInt(), 0xFF24504B.toInt())

    /** A card on a private screen. */
    val privateTile = LineColour(0xFF2C1D45.toInt(), 0xFF2C1D45.toInt())

    /** What you wrote, in Private. */
    val privateBubble = LineColour(0xFF38275A.toInt(), 0xFF38275A.toInt())

    /** The knob of a switch. */
    val knob = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    /** The part of a file that has arrived. */
    val progress = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    /** The chosen part of a slider. */
    val slider = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** How far a sound has played. */
    val progressNeel = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    /** The button that makes a page private or acts on a private page. */
    val privateButton = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    /** The bar turned inside out: what you write goes to the connected assistant. */
    val bubble = LineColour(0xFFF2F6EC.toInt(), 0xFF0B2322.toInt())

    /** The quiet disc in the row of the open bubble. */
    val bubbleDisc = LineColour(0xFFE0E9DE.toInt(), 0xFF1F4A46.toInt())
}

/** Words and signs. The name in a box file under "words". */
object LineWords {
    /** All words and icons. */
    val words = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** Second lines. */
    val quiet = LineColour(0xFF4C6560.toInt(), 0xFFA9C0B8.toInt())

    /** The handle for moving a row. */
    val grip = LineColour(0xFF5C736E.toInt(), 0xFFA9C0B8.toInt())

    /** Words on a coloured ground. */
    val white = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    /** Words on a dark heading. */
    val light = LineColour(0xFFF2F6EC.toInt(), 0xFFF2F6EC.toInt())

    /** Second line on a dark heading. */
    val lightQuiet = LineColour(0xFFC5D5CD.toInt(), 0xFFA9C0B8.toInt())

    /** A gold dot or line. */
    val gold = LineColour(0xFFFFB21A.toInt(), 0xFFFFB21A.toInt())

    /** Words and icons in the bar. */
    val barWords = LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt())

    /** The hint in the empty bar. */
    val barHint = LineColour(0xFFC5D5CD.toInt(), 0xFF3E5F59.toInt())

    /** The Lemma sign, the cursor and the head of the loading line. */
    val barMark = LineColour(0xFFFFB21A.toInt(), 0xFFC41E4A.toInt())

    /** Words on the first button. */
    val buttonWords = LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt())

    /** Words on gold. */
    val onGold = LineColour(0xFF12312F.toInt(), 0xFF12312F.toInt())

    /** Words on Claude's strip and heading. */
    val claudeWords = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The sign in the round Personal mark. */
    val badgeWords = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    /** Words on mint. */
    val mintWords = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    /** Words on the Personal label. */
    val mintLabelWords = LineColour(0xFF0F4F3A.toInt(), 0xFF0F4F3A.toInt())

    /** Words that call you. */
    val alarmWords = LineColour(0xFFC41E4A.toInt(), 0xFFFF8DA3.toInt())

    /** The dot of a step still to come, on a dark panel. */
    val stepNextDark = LineColour(0xFF5F8A80.toInt(), 0xFF7FA69B.toInt())

    /** The ℓ on the pen’s panel when something is wrong. */
    val raisedAlarm = LineColour(0xFFF5A3B5.toInt(), 0xFFFF8DA3.toInt())

    /** Words on the paper sample. */
    val paperWords = LineColour(0xFF3B3222.toInt(), 0xFF3B3222.toInt())

    /** The dot of a step still to come, on Claude’s gold. */
    val stepNext = LineColour(0xFF8A5E00.toInt(), 0xFFC2964A.toInt())

    /** The same dot on sea. */
    val stepNextSea = LineColour(0xFFB5D8D3.toInt(), 0xFF8DBBB4.toInt())

    /** The same dot on the green of a routine. */
    val stepNextLeaf = LineColour(0xFFCFE8DC.toInt(), 0xFF8FBAA2.toInt())

    /** The same dot on hibiscus and on stone. */
    val stepNextLight = LineColour(0xFFFFD5DE.toInt(), 0xFFFFD5DE.toInt())

    /** The ℓ on Claude’s gold. */
    val claudeMark = LineColour(0xFF12312F.toInt(), 0xFFFFB21A.toInt())

    /** The dot inside a loop, and in the open place. */
    val loopDot = LineColour(0xFFC41E4A.toInt(), 0xFFFFB21A.toInt())

    /** Words about Private. */
    val violetWords = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    /** Sea as a line or a word. */
    val seaWords = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    /** Neel as a line or a word. */
    val neelWords = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    /** Brick as a line or a word. */
    val brickWords = LineColour(0xFFB0461B.toInt(), 0xFFFFA47C.toInt())

    /** Leaf as a line or a word. */
    val leafWords = LineColour(0xFF1B7F5A.toInt(), 0xFF8BCFAD.toInt())

    /** Words in Private. */
    val privateWords = LineColour(0xFFF1EAFB.toInt(), 0xFFF1EAFB.toInt())

    /** Second lines in Private. */
    val privateQuiet = LineColour(0xFFDDD0F2.toInt(), 0xFFDDD0F2.toInt())

    /** The Lemma sign and hint in Private. */
    val privateMark = LineColour(0xFFCDB8F2.toInt(), 0xFFCDB8F2.toInt())

    /** Words on the light violet button. */
    val onPrivateLight = LineColour(0xFF241736.toInt(), 0xFF241736.toInt())

    /** Words on the button for your own sign-in. */
    val personalButtonWords = LineColour(0xFFFFFFFF.toInt(), 0xFF0F4F3A.toInt())

    /** Second line in the reading view. */
    val paperQuiet = LineColour(0xFF4C5A4E.toInt(), 0xFFA9B8AE.toInt())

    /** Words on a quiet private ground. */
    val violetPaleWords = LineColour(0xFF33205C.toInt(), 0xFFE4D8F7.toInt())

    /** Second line on a quiet private ground. */
    val violetPaleQuiet = LineColour(0xFF4B3578.toInt(), 0xFFCDB8F2.toInt())

    /** Words on the Private label on a coloured field. */
    val violetLabelWords = LineColour(0xFFFFFFFF.toInt(), 0xFF241736.toInt())

    /** Second line on a neel field. */
    val neelQuiet = LineColour(0xFFC9D0F6.toInt(), 0xFFC9D0F6.toInt())

    /** Second line on a dark panel. */
    val raisedQuiet = LineColour(0xFFA9C0B8.toInt(), 0xFFA9C0B8.toInt())

    /** A dot still to come, on a dark panel. */
    val raisedFaint = LineColour(0xFF4D6F69.toInt(), 0xFF4D6F69.toInt())

    /** Quiet dots on a lotus field, never words: 3.7 to 1 by day. */
    val lotusQuiet = LineColour(0xFF8A5A66.toInt(), 0xFFE3B3BF.toInt())

    /** A dot or a line still to come, never words. */
    val dotQuiet = LineColour(0xFF8FA79B.toInt(), 0xFF5F8A80.toInt())

    /** Second line on a sea field. */
    val seaQuiet = LineColour(0xFFD9EEEA.toInt(), 0xFFD9EEEA.toInt())

    /** The Personal sign on a private screen. */
    val privateMint = LineColour(0xFFBFE6D0.toInt(), 0xFFBFE6D0.toInt())

    /** The tick on a switch that is on. */
    val knobOn = LineColour(0xFF1B7F5A.toInt(), 0xFF17664A.toInt())

    /** The dash on a switch that is off. */
    val knobOff = LineColour(0xFF5C736E.toInt(), 0xFF5C736E.toInt())

    /** A gold sign on the first button. */
    val buttonGold = LineColour(0xFFFFB21A.toInt(), 0xFF12312F.toInt())

    /** Words on the private button. */
    val privateButtonWords = LineColour(0xFFFFFFFF.toInt(), 0xFF241736.toInt())

    /** What you write in it. */
    val bubbleWords = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** Its hint. */
    val bubbleHint = LineColour(0xFF4C6560.toInt(), 0xFFA9C0B8.toInt())
}

/** Lines and edges. The name in a box file under "line". */
object LineEdge {
    /** Thin line between rows. */
    val line = LineColour(0xFFD9E2D9.toInt(), 0xFF24504B.toInt())

    /** The edge of a second button. */
    val outline = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The edge of the chosen one. */
    val chosenEdge = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The edge of a chip or a field. */
    val chipEdge = LineColour(0xFF8FA79B.toInt(), 0xFF4D7D75.toInt())

    /** The edge of a field you type in. */
    val fieldEdge = LineColour(0xFF6F8A80.toInt(), 0xFF4D7D75.toInt())

    /** The edge of a button that closes or deletes. */
    val alarmEdge = LineColour(0xFFC41E4A.toInt(), 0xFFFF8DA3.toInt())

    /** The edge of a private button. */
    val violetEdge = LineColour(0xFF5B3F96.toInt(), 0xFFCDB8F2.toInt())

    /** The ring of a number in a sea group. */
    val seaEdge = LineColour(0xFF0E6F68.toInt(), 0xFF7FD6C8.toInt())

    /** The ring of a number in a neel group. */
    val neelEdge = LineColour(0xFF2F3FA8.toInt(), 0xFFA9B6FF.toInt())

    /** The gap between two coloured rows. */
    val gapLine = LineColour(0xFFFFFFFF.toInt(), 0xFF0B2322.toInt())

    /** The edge around the open page. */
    val goldEdge = LineColour(0xFFFFB21A.toInt(), 0xFFFFB21A.toInt())

    /** The edge of Stop on Claude's strip. */
    val claudeEdge = LineColour(0xFF12312F.toInt(), 0xFFF2F6EC.toInt())

    /** The edge of a second button on a coloured field. */
    val whiteEdge = LineColour(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())

    /** Thin line in Private. */
    val privateLine = LineColour(0xFF33264A.toInt(), 0xFF33264A.toInt())

    /** The edge of a second button in Private. */
    val privateEdge = LineColour(0xFFF1EAFB.toInt(), 0xFFF1EAFB.toInt())

    /** The edge of the number in the bar. */
    val barEdge = LineColour(0xFFF2F6EC.toInt(), 0xFF12312F.toInt())

    /** The edge of the number in the private bar. */
    val privateBarEdge = LineColour(0xFFF2F6EC.toInt(), 0xFFF2F6EC.toInt())

    /** The edge of a done mark, same as its ground. */
    val leafEdge = LineColour(0xFF1B7F5A.toInt(), 0xFF17664A.toInt())

    /** The edge of a button on a quiet private ground. */
    val violetPaleEdge = LineColour(0xFF33205C.toInt(), 0xFFCDB8F2.toInt())

    /** Thin line on a quiet private ground. */
    val violetPaleLine = LineColour(0xFFCDBCEB.toInt(), 0xFF54426F.toInt())

    /** Thin line on mint. */
    val mintLine = LineColour(0xFFAED3BE.toInt(), 0xFF3A6B52.toInt())

    /** The edge of a button on mint. */
    val mintEdge = LineColour(0xFF0F4F3A.toInt(), 0xFFDDEFE4.toInt())

    /** Thin line on a sea field. */
    val seaLine = LineColour(0xFF5FA8A1.toInt(), 0xFF3E7F79.toInt())

    /** The edge of a chip on a sea field. */
    val seaChipEdge = LineColour(0xFFA8D5CF.toInt(), 0xFFA8D5CF.toInt())

    /** A thin line on a hibiscus field. */
    val hibiscusLine = LineColour(0xFFE0899C.toInt(), 0xFFC46C82.toInt())

    /** The thick quiet line, 8 high, below a widget. */
    val bandLine = LineColour(0xFFF1F5EE.toInt(), 0xFF163A37.toInt())

    /** A thin line on tint. */
    val tintLine = LineColour(0xFFA9BDB2.toInt(), 0xFF4D7D75.toInt())

    /** The edge of a chip on a dark sheet. */
    val raisedChipEdge = LineColour(0xFFA9C0B8.toInt(), 0xFFA9C0B8.toInt())

    /** A line between two rows on a dark panel. */
    val raisedLine = LineColour(0xFF35554F.toInt(), 0xFF2F5C57.toInt())

    /** A broken ring: leave it out. */
    val quietEdge = LineColour(0xFF4C6560.toInt(), 0xFFA9C0B8.toInt())

    /** The edge of a chip on a dark panel. */
    val raisedEdge = LineColour(0xFF8FB0A8.toInt(), 0xFF8FB0A8.toInt())

    /** The edge of a colour to choose, so that dark colours stand out at night. */
    val swatchEdge = LineColour(0xFFFFFFFF.toInt(), 0xFFA9C0B8.toInt())
}

/**
 * The app that is connected. [colour] is the rim, the round behind the sign, the arrow and the cursor of the bubble,
 * [mark] the sign on that round. [near] is the disc behind the sign of the everyday bar while the app is connected,
 * [nearMark] the sign on it. For OTHER [near] is a ring of 2 dp, not a disc.
 */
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
