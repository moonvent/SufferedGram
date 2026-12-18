package dev.tgclient.td

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class TdEnvironmentTest {
    @Test
    fun detectsTestNumbersWithOrWithoutFormatting() {
        for (number in listOf("9996621234", "+999 66 2 1234", "+99966-2-1234", "9996611234", "9996631234")) {
            assertEquals(number, TdEnvironment.Test, TdEnvironment.forPhoneNumber(number))
        }
        assertEquals("9996621234", normalizePhoneNumber("+999 66-2-1234"))
    }

    @Test
    fun regularNumbersUseProduction() {
        for (number in listOf("1234567890", "9996721234", "19996621234")) {
            assertEquals(number, TdEnvironment.Production, TdEnvironment.forPhoneNumber(number))
        }
    }

    @Test
    fun selectsDistinctTdlibDirectoriesAndServerFlags() {
        val filesDir = File("app-files").absoluteFile
        val production = AccountSlot.Production.parameters(filesDir)
        assertEquals(false, production.useTestDc)
        assertEquals(File(filesDir, "td").path, production.databaseDirectory)
        assertEquals(File(filesDir, "td_files").path, production.filesDirectory)

        val test = AccountSlot.LegacyTest.parameters(filesDir)
        assertEquals(true, test.useTestDc)
        assertEquals(File(filesDir, "td_test").path, test.databaseDirectory)
        assertEquals(File(filesDir, "td_test_files").path, test.filesDirectory)
    }

    @Test
    fun restoresTheSelectedEnvironmentAndDefaultsToProduction() {
        assertEquals(TdEnvironment.Production, TdEnvironment.fromKey(null))
        assertEquals(TdEnvironment.Production, TdEnvironment.fromKey(TdEnvironment.Production.key))
        assertEquals(TdEnvironment.Test, TdEnvironment.fromKey(TdEnvironment.Test.key))
    }
}
