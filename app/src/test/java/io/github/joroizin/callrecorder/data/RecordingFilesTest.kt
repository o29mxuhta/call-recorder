package io.github.joroizin.callrecorder.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecordingFilesTest {
    @Test fun reservesBaseNameWhenAvailable() {
        assertEquals("stamp.m4a", reserveRecordingName("stamp") { true })
    }

    @Test fun skipsReservedNamesInOrder() {
        val attempts = mutableListOf<String>()
        val result = reserveRecordingName("stamp") {
            attempts += it
            it == "stamp_3.m4a"
        }
        assertEquals("stamp_3.m4a", result)
        assertEquals(listOf("stamp.m4a", "stamp_2.m4a", "stamp_3.m4a"), attempts)
    }

    @Test fun exactDocumentDoesNotFallBackByName() {
        val uri = "content://provider/tree/one/document/id"
        assertEquals(uri, locateRecording(uri, { error("private") }, { it }, "one", setOf("two")) { _, _ ->
            error("must not open another folder for a URI")
        })
    }

    @Test fun privateFileTakesPrecedenceOverChosenFolder() {
        assertEquals("private", locateRecording("stamp.m4a", { "private" }, { error("document") }, "one", setOf("two")) { _, _ ->
            error("must not search after finding the private file")
        })
    }

    @Test fun legacyLookupChecksCurrentThenPastWithoutRepeatingCurrent() {
        val visited = mutableListOf<String>()
        val result = locateRecording("stamp.m4a", { null }, { error("document") }, "one", linkedSetOf("one", "two", "three")) { tree, name ->
            visited += tree
            assertEquals("stamp.m4a", name)
            "found".takeIf { tree == "two" }
        }
        assertEquals("found", result)
        assertEquals(listOf("one", "two"), visited)
    }

    @Test fun legacyLookupStillChecksPastFoldersAfterReturningToPrivateStorage() {
        val visited = mutableListOf<String>()
        val result = locateRecording<String>("missing.m4a", { null }, { error("document") }, null, setOf("previous")) { tree, _ ->
            visited += tree
            null
        }
        assertNull(result)
        assertEquals(listOf("previous"), visited)
    }
}
