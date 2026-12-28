/*
 * Copyright 2025-2026 the original author or authors.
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

package com.alibaba.cloud.ai.studio.core.ai2graph;

import com.alibaba.cloud.ai.studio.core.base.manager.ModelManager;
import com.alibaba.cloud.ai.studio.core.base.manager.ProviderManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * {@link AiToGraphService} 能不能被 Spring 实例化——本模块唯一的上下文测试。
 *
 * <p>
 * 为什么必须有这条：本类有<b>两个</b>构造器，而谁都没标 {@code @Autowired} 时，Spring 的
 * {@code determineCandidateConstructors} 返回 null，回退到 {@code SimpleInstantiationStrategy} 后要求无参
 * 构造器，于是整个应用起不来（真实事故：评审用 spring-beans 6.1.15 复现出
 * {@code Failed to instantiate [AiToGraphService]: No default constructor found}）。而模块里其它测试全是
 * {@code new} 出来的对象或 mock，一个 Spring 上下文都没起——只靠它们永远发现不了这条，所以这里起一个最小上下文
 * 把"能注入"钉住：注解被删掉、或再加一个 public 构造器，这条就会红。
 *
 * <p>
 * 用 {@link ApplicationContextRunner} 而不是 {@code @SpringBootTest}：不起整个应用（要 MySQL / Redis / Nacos）、
 * 几百毫秒内跑完，只注册本类与它真正需要的那两个 bean。注意本类必须按<b>类型</b>注册（不给实例），否则就成了
 * 测试自己 new、Spring 的构造器选择根本没被跑到，这条钉子也就假绿了。
 */
class AiToGraphServiceContextTest {

	/**
	 * 两个协作者用 Mockito 替身，并<b>按实例</b>注册成单例 bean：注册单例不会再走一遍字段注入
	 * （{@code ModelManager}/{@code ProviderManager} 是真的 Spring 组件，它们自己还要注入 mapper 与
	 * redis，替身实例若走字段注入会连带把那些依赖也要求出来）。本类则按<b>类型</b>注册，这样
	 * {@code AiToGraphService} 是 Spring 亲手实例化的——测试要钉的正是这一步。
	 */
	private static final ModelManager MODEL_MANAGER = mock(ModelManager.class);

	private static final ProviderManager PROVIDER_MANAGER = mock(ProviderManager.class);

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
		.withInitializer(context -> {
			context.getBeanFactory().registerSingleton("modelManager", MODEL_MANAGER);
			context.getBeanFactory().registerSingleton("providerManager", PROVIDER_MANAGER);
		})
		.withUserConfiguration(AiToGraphService.class);

	@Test
	void theServiceIsInstantiableBySpring() {
		contextRunner.run(context -> {
			assertThat(context).hasSingleBean(AiToGraphService.class);
			assertThat(context.getStartupFailure()).isNull();
		});
	}

	/**
	 * 与上一条配成一对的前提钉子：本类只能有<b>一个</b> public 构造器，且它必须带 {@code @Autowired}。Spring
	 * 对"多个构造器且都不标注解"是硬失败，所以这两条同时成立才保证上面那个上下文起得来。
	 */
	@Test
	void theInjectableConstructorIsTheOnlyPublicOneAndIsAnnotated() {
		assertThat(AiToGraphService.class.getConstructors()).hasSize(1);
		assertThat(AiToGraphService.class.getConstructors()[0].isAnnotationPresent(Autowired.class)).isTrue();
	}

}
