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
package com.alibaba.cloud.ai.studio.generator.generator.invoke;

/**
 * 退避等待的注入点，对应 Dify 的 {@code time.sleep(delay)}。
 *
 * <p>
 * Dify 的测试用 monkeypatch 把 {@code time.sleep} 换成不等待；Java 里 {@code Thread.sleep} 换不掉，所以把"等一会儿"
 * 抽成接口：生产用 {@link #DEFAULT}（真的睡），测试用只记录时长的实现。只影响 {@code generator.invoke} 包内部，
 * 模型客户端（{@code llm} 包）不认识它。
 */
@FunctionalInterface
public interface Sleeper {

	/** 生产环境的实现：让当前线程睡 {@code millis} 毫秒。 */
	Sleeper DEFAULT = Thread::sleep;

	/**
	 * 让当前线程等待 {@code millis} 毫秒。
	 * @param millis 等待时长（毫秒）
	 * @throws InterruptedException 等待期间线程被中断；抛出时中断标志已被清除，由调用方决定是否恢复
	 * @see runner.py:1151 time.sleep(delay)
	 */
	void sleep(long millis) throws InterruptedException;

}
