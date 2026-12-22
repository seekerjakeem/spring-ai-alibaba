package com.alibaba.cloud.ai.studio.generator.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageJsonException;
import com.alibaba.cloud.ai.studio.generator.generator.invoke.StageSchemaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class GenerateResultTest {

	private static final ObjectMapper JSON = new ObjectMapper();

	private static JsonNode json(String text) {
		try {
			return JSON.readTree(text);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Test void emptyResultCarriesTheAdminSkeleton() {
		GenerateResult r = GenerateResult.empty();
		assertEquals("", r.appName()); assertEquals("", r.icon()); assertEquals("", r.message());
		assertEquals("", r.error()); assertTrue(r.errors().isEmpty());
		assertEquals(json("{\"nodes\":[],\"edges\":[],\"global_config\":{\"history_config\":{\"history_switch\":false,\"history_max_round\":5},"
				+ "\"variable_config\":{\"conversation_params\":[]}}}"), JSON.valueToTree(r.config()));
	}
	@Test void withErrorsJoinsDetailsWithSemicolons() {
		GenerateResult r = GenerateResult.empty().withErrors(List.of(
				GenerateError.of(ErrorCode.MISSING_START, "a"), GenerateError.of(ErrorCode.GRAPH_CYCLE, "b", "n1")));
		assertEquals("a; b", r.error()); assertEquals(2, r.errors().size());
		assertFalse(r.errors().get(0).toMap().containsKey("node_id"));
		assertEquals("n1", r.errors().get(1).toMap().get("node_id"));
		assertEquals("GRAPH_CYCLE", r.errors().get(1).toMap().get("code"));
		assertNull(GenerateError.of(ErrorCode.EMPTY_PLAN, "x", "").nodeId());
	}
	@Test void toMapUsesTheEnvelopeKeys() {
		assertEquals(List.of("config", "app_name", "icon", "message", "error", "errors"),
				new ArrayList<>(GenerateResult.empty().toMap().keySet()));
		assertEquals(List.of("title", "description", "app_name", "icon", "nodes", "start_inputs"),
				new ArrayList<>(new PlanEvent("t", "d", "n", "📦", List.of(), List.of()).toMap().keySet()));
	}
	@Test void errorCodeHasTheDifyCodesPlusTheAdminAdditionsInOrder() {
		assertEquals("INVALID_JSON,INVALID_SCHEMA,EMPTY_INSTRUCTION,INSTRUCTION_TOO_LONG,DUPLICATE_NODE_ID,GRAPH_CYCLE,EMPTY_PLAN,"
				+ "UNKNOWN_NODE_REFERENCE,INVALID_CONTAINER,UNRESOLVED_REFERENCE,UNKNOWN_TOOL,MISSING_TERMINAL,MISSING_START,DANGLING_EDGE,"
				+ "INVALID_BRANCH_HANDLE,INVALID_HTTP_BODY,MODEL_ERROR,MISSING_SUCCESSOR,MULTIPLE_TERMINAL,INVALID_NODE_ID,"
				+ "MISSING_DEFAULT_BRANCH,UNWIRED_BRANCH,UNKNOWN_RESOURCE",
				String.join(",", Arrays.stream(ErrorCode.values()).map(Enum::name).toList()));
	}
	@Test void stageExceptionsCarryTheStageAndDifyWording() {
		assertEquals("Planner JSON invalid: Non-object JSON: list", new StageJsonException("Planner", "Non-object JSON: list").getMessage());
		assertEquals("Builder node2 schema invalid: missing 'config' object",
				new StageSchemaException("Builder node2", "missing 'config' object").getMessage());
		assertEquals("Builder node2", new StageSchemaException("Builder node2", "x").stage);
	}
}
