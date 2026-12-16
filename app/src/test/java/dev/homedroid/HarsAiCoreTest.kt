package dev.homedroid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HarsAiCoreTest {
    @Test fun onlyReadOnlyProfilesAreEnabledInitially() {
        assertTrue(HarsAiCore.validMode("read_only"))
        assertTrue(HarsAiCore.validMode("safe"))
        assertTrue(HarsAiCore.validMode("diagnostics"))
        assertFalse(HarsAiCore.validMode("controlled"))
        assertFalse(HarsAiCore.validMode("autonomous"))
    }

    @Test fun acceptsLocalHttpAndHttpsEndpoints() {
        assertNull(HarsAiCore.endpointProblem("http://fedora.local:8090"))
        assertNull(HarsAiCore.endpointProblem("https://fedora.example/hars/bridge"))
        assertNull(HarsAiCore.endpointProblem(""))
    }

    @Test fun rejectsCredentialsQueriesAndFragments() {
        assertTrue(HarsAiCore.endpointProblem("http://user:pass@fedora.local:8090") != null)
        assertTrue(HarsAiCore.endpointProblem("http://fedora.local:8090?token=secret") != null)
        assertTrue(HarsAiCore.endpointProblem("http://fedora.local:8090/#status") != null)
        assertTrue(HarsAiCore.endpointProblem("file:///etc/passwd") != null)
    }
}
