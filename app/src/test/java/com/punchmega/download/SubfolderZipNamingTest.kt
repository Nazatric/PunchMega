package com.punchmega.download

import org.junit.Assert.assertEquals
import org.junit.Test

class SubfolderZipNamingTest {
    @Test fun selectedSubfolderUsesItsOwnName() {
        assertEquals("Intermediate.zip", ZipArchiveName.forSelection("Intermediate", "Prototype UE 5.9", "https://mega.nz/folder/link#key"))
        assertEquals("Prototype UE 5.9.zip", ZipArchiveName.forSelection(null, "Prototype UE 5.9", "https://mega.nz/folder/link#key"))
    }
}
