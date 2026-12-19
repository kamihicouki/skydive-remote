package jp.solutus.skydiveremote.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAccumulatorTest {
    @Test
    fun accumulatesMultipleSegmentsAcrossToggleModePauses() {
        val acc = TranscriptAccumulator()
        assertFalse(acc.hasAnyContent())

        assertEquals("このファイルを", acc.onPartial("このファイルを"))
        assertEquals("このファイルを開いて", acc.commitSegment("このファイルを開いて"))
        assertTrue(acc.hasAnyContent())

        // User pauses 2 seconds, then continues speaking a second sentence
        assertEquals("このファイルを開いて テストを実行して", acc.onPartial("テストを実行して"))
        val finalResult = acc.consumeFinalTranscript("テストを実行してください")

        assertEquals("このファイルを開いて テストを実行してください", finalResult)
        assertFalse("consumeFinalTranscript must reset state cleanly", acc.hasAnyContent())
    }

    @Test
    fun fallsBackToPendingPartialWhenRecognizerTimesOutOnStop() {
        val acc = TranscriptAccumulator()
        acc.commitSegment("右上のボタンを")
        acc.onPartial("クリックして")

        val finalResult = acc.consumeFinalTranscript(latestResult = null)
        assertEquals("右上のボタンを クリックして", finalResult)
    }
}
