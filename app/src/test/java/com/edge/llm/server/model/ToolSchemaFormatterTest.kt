package com.edge.llm.server.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSchemaFormatterTest {

    @Test
    fun `omits empty required array while keeping properties`() {
        val def = ToolDefinition(
            name = "get_device_time",
            description = "Returns time",
            parametersJson = """{"type":"object","properties":{},"required":[]}"""
        )
        val json = Json.parseToJsonElement(ToolSchemaFormatter.formatToolDescriptionJson(def)).jsonObject
        val params = json["parameters"]!!.jsonObject
        assertFalse(params.containsKey("required"))
        assertTrue(params.containsKey("properties"))
    }

    @Test
    fun `preserves non-empty required array`() {
        val def = ToolDefinition(
            name = "get_weather",
            description = "Returns weather",
            parametersJson = """{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}"""
        )
        val json = Json.parseToJsonElement(ToolSchemaFormatter.formatToolDescriptionJson(def)).jsonObject
        val params = json["parameters"]!!.jsonObject
        assertTrue(params.containsKey("required"))
    }
}
