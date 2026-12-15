package net.msrandom.minecraftcodev.mixins

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.msrandom.minecraftcodev.mixins.runtime.fabricCompatibility
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class FabricCompatibilityTests {
    private fun compatibility(metadata: String) = fabricCompatibility(Json.parseToJsonElement(metadata).jsonObject)

    @Test fun selectsLocalCaptureRulesFromMinimumLoaderVersion() {
        assertEquals(9002, compatibility("{}"))
        assertEquals(9002, compatibility("""{"depends":{"fabricloader":">=0.8.2"}}"""))
        assertEquals(10000, compatibility("""{"depends":{"fabric-loader":">=0.12.0-beta.1"}}"""))
        assertEquals(14000, compatibility("""{"depends":{"fabricloader":"^0.16.0"}}"""))
    }

    @Test fun accountsForAlternativesAndExcludedVersions() {
        assertEquals(9002, compatibility("""{"depends":{"fabricloader":[">=0.16.0","0.11.x"]}}"""))
        assertEquals(10000, compatibility("""{"depends":{"fabricloader":">=0.8.2"},"breaks":{"fabricloader":"<0.13.0"}}"""))
        assertThrows(IllegalArgumentException::class.java) {
            compatibility("""{"depends":{"fabricloader":"0.11.x"},"breaks":{"fabricloader":"<0.13.0"}}""")
        }
    }
}
