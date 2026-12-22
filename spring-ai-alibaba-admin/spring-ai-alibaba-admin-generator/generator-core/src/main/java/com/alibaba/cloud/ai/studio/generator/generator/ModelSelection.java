/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.studio.generator.generator;

/**
 * 用户在界面上选定、生成器必须盖到模型节点上的模型三元组。
 *
 * <p>
 * 对应 admin 的 {@code model_config}：{@code provider} 是模型供应商 id、{@code modelId} 是模型标识、
 * {@code mode} 是调用模式（admin 目前只有 {@code chat}）。生成时由控制者从资源目录里选定后传进来；
 * {@code mode} 允许为空，缺省补 {@code chat}（设计文档 §9.6 的 {@code stampSelectedModel}）。
 *
 * @param provider 模型供应商 id
 * @param modelId 模型标识
 * @param mode 调用模式，可为空
 * @see docs/superpowers/specs/2026-12-19-saa-workflow-generator-design.md §9.6
 */
public record ModelSelection(String provider, String modelId, String mode) {
}
