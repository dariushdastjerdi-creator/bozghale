package com.dastjerdi.phoneassistant.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EndpointResolverTest {
    @Test
    fun baseUrlGetsChatCompletionsPath() {
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            EndpointResolver.chatCompletionsUrl("https://api.example.com/v1/")
        )
    }

    @Test
    fun completeEndpointIsNotDuplicated() {
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            EndpointResolver.chatCompletionsUrl("https://api.example.com/v1/chat/completions")
        )
    }

    @Test
    fun insecureEndpointIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            EndpointResolver.chatCompletionsUrl("http://api.example.com/v1")
        }
    }

    @Test
    fun endpointWithEmbeddedCredentialsIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            EndpointResolver.chatCompletionsUrl("https://user:pass@api.example.com/v1")
        }
    }

    @Test
    fun endpointWithQueryIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            EndpointResolver.chatCompletionsUrl("https://api.example.com/v1?key=secret")
        }
    }
}
