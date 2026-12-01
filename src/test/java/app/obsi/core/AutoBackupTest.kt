package app.obsi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBackupTest {
    @Test fun keysAndSecretsAreBlanked() {
        val json = """{"esvKey":"abc123","updateToken":"ghp_x","cloudKey":"k\"q","secret":"pw","password":"p2","key":"card-7","title":"Keep me"}"""
        val out = AutoBackup.scrub(json)
        assertFalse(out.contains("abc123")); assertFalse(out.contains("ghp_x")); assertFalse(out.contains("pw\""))
        assertFalse(out.contains("p2")); assertFalse(out.contains("k\\\"q"))
        assertTrue(out.contains("\"key\":\"card-7\"")); assertTrue(out.contains("Keep me"))
        assertEquals(out, AutoBackup.scrub(out))
    }

    @Test fun spacedJsonToo() {
        val out = AutoBackup.scrub("{\n  \"apiBibleKey\" : \"zzz\",\n  \"user\": \"jake\"\n}")
        assertFalse(out.contains("zzz")); assertTrue(out.contains("jake"))
    }
}
